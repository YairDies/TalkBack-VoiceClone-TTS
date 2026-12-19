// SPDX-License-Identifier: Apache-2.0
package com.talkbackvoiceclone.app.download

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.work.CoroutineWorker
import androidx.work.ForegroundInfo
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.talkbackvoiceclone.app.ModelManagerActivity
import com.talkbackvoiceclone.tts.model.ModelCatalog
import com.talkbackvoiceclone.tts.model.ModelDownloader
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.CancellationException
import java.util.concurrent.atomic.AtomicLong

/**
 * Downloads one model with WorkManager as a long-running foreground worker.
 *
 * setForeground() is used because a 285 MB - 1.6 GB download can run for many minutes.
 * On Android 14+ the same work could instead be scheduled as a User-Initiated Data
 * Transfer (UIDT) job (JobScheduler.setUserInitiated(true) + RUN_USER_INITIATED_JOBS):
 * UIDT has no foreground-service time limit, while this foreground service is capped at
 * six hours on Android 15. These model sizes fit comfortably inside that cap, so the
 * simpler WorkManager path is used; the resumable downloader is shared and can be moved
 * behind a UIDT JobService later without changing the storage format.
 */
class ModelDownloadWorker(
    context: Context,
    params: WorkerParameters,
) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        val modelId = inputData.getString(KEY_MODEL_ID)
            ?: return Result.failure(workDataOf(KEY_ERROR to "missing model id"))
        val model = ModelCatalog.byId(modelId)
            ?: return Result.failure(workDataOf(KEY_ERROR to "unknown model: " + modelId))

        createChannel()
        val initial = buildNotification(model, 0L, model.totalBytes, "Preparing download…")
        setForeground(foregroundInfo(initial))

        val doneBytes = AtomicLong(0L)
        return coroutineScope {
        val ticker = launch {
            while (isActive) {
                val done = doneBytes.get()
                val percent = if (model.totalBytes > 0) ((done * 100L) / model.totalBytes).toInt() else 0
                setProgress(workDataOf(KEY_PERCENT to percent, KEY_DONE_BYTES to done, KEY_TOTAL_BYTES to model.totalBytes))
                val notification = buildNotification(model, done, model.totalBytes, null)
                runCatching {
                    val nm = applicationContext.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                    nm.notify(NOTIFICATION_ID, notification)
                }
                runCatching { setForeground(foregroundInfo(notification)) }
                delay(750)
            }
        }

        try {
            withContext(Dispatchers.IO) {
                ModelDownloader.download(
                    context = applicationContext,
                    model = model,
                    onProgress = { done, _ -> doneBytes.set(done) },
                    isCancelled = { isStopped },
                )
            }
            ticker.cancel()
            val done = buildNotification(model, model.totalBytes, model.totalBytes, "Download complete")
            runCatching {
                val nm = applicationContext.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                nm.notify(NOTIFICATION_ID, done)
            }
            Result.success(workDataOf(KEY_MODEL_ID to modelId, KEY_PERCENT to 100))
        } catch (c: CancellationException) {
            ticker.cancel()
            Result.failure(workDataOf(KEY_ERROR to "cancelled"))
        } catch (t: Throwable) {
            ticker.cancel()
            Result.failure(workDataOf(KEY_ERROR to (t.message ?: t.javaClass.simpleName)))
        }
        }
    }

    private fun createChannel() {
        val nm = applicationContext.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (nm.getNotificationChannel(CHANNEL_ID) == null) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                applicationContext.getString(com.talkbackvoiceclone.app.R.string.download_channel_name),
                NotificationManager.IMPORTANCE_LOW,
            ).apply {
                description = applicationContext.getString(com.talkbackvoiceclone.app.R.string.download_channel_description)
                setShowBadge(false)
            }
            nm.createNotificationChannel(channel)
        }
    }

    private fun foregroundInfo(notification: Notification): ForegroundInfo =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ForegroundInfo(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            ForegroundInfo(NOTIFICATION_ID, notification)
        }

    private fun buildNotification(
        model: ModelCatalog.ModelInfo,
        doneBytes: Long,
        totalBytes: Long,
        statusOverride: String?,
    ): Notification {
        val context = applicationContext
        val intent = Intent(context, ModelManagerActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val pending = PendingIntent.getActivity(
            context,
            0,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val percent = if (totalBytes > 0) ((doneBytes * 100L) / totalBytes).toInt().coerceIn(0, 100) else 0
        val status = statusOverride ?: (percent.toString() + "% · " +
            String.format(java.util.Locale.US, "%.1f / %.1f MB", doneBytes / 1048576.0, totalBytes / 1048576.0))
        val builder = Notification.Builder(context, CHANNEL_ID)
        return builder
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle(context.getString(com.talkbackvoiceclone.app.R.string.download_notification_title, model.title))
            .setContentText(status)
            .setContentIntent(pending)
            .setOnlyAlertOnce(true)
            .setOngoing(true)
            .setProgress(100, percent, statusOverride == "Preparing download…")
            .build()
    }

    companion object {
        const val KEY_MODEL_ID = "model_id"
        const val KEY_PERCENT = "percent"
        const val KEY_DONE_BYTES = "done_bytes"
        const val KEY_TOTAL_BYTES = "total_bytes"
        const val KEY_ERROR = "error"
        const val CHANNEL_ID = "model_downloads"
        const val NOTIFICATION_ID = 4711

        fun uniqueWorkName(modelId: String): String = "model-download-" + modelId
    }
}
