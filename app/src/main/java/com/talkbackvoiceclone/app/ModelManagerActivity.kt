// SPDX-License-Identifier: Apache-2.0
package com.talkbackvoiceclone.app

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.StatFs
import android.view.LayoutInflater
import android.widget.Toast
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.workDataOf
import com.talkbackvoiceclone.app.databinding.ActivityModelManagerBinding
import com.talkbackvoiceclone.app.databinding.ItemModelBinding
import com.talkbackvoiceclone.app.download.ModelDownloadWorker
import com.talkbackvoiceclone.tts.BackendPolicy
import com.talkbackvoiceclone.tts.PerformanceMode
import com.talkbackvoiceclone.tts.model.ModelCatalog
import java.util.Locale

/**
 * Lists the downloadable TTS backends and drives WorkManager downloads.
 *
 * The download itself is resumable and SHA-256 verified in ModelDownloader; this screen
 * only displays progress and lets the user start, cancel, retry or delete a model.
 */
class ModelManagerActivity : Activity() {

    private enum class Action { DOWNLOAD, CANCEL, RETRY, DELETE }

    private class Row(
        val model: ModelCatalog.ModelInfo,
        val item: ItemModelBinding,
        val workName: String,
    ) {
        var action: Action = Action.DOWNLOAD
        var progress: Int = 0
        var running: Boolean = false
        var error: String? = null
    }

    private lateinit var binding: ActivityModelManagerBinding
    private val rows = ArrayList<Row>()
    private val handler = Handler(Looper.getMainLooper())
    private val poll = object : Runnable {
        override fun run() {
            refreshStates()
            handler.postDelayed(this, 500)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityModelManagerBinding.inflate(layoutInflater)
        setContentView(binding.root)
        binding.backendInfo.text = BackendPolicy.resolve(this).summary
        binding.performanceSwitch.isChecked = PerformanceMode.isEnabled(this)
        binding.performanceSwitch.setOnCheckedChangeListener { _, checked ->
            PerformanceMode.setEnabled(this, checked)
            Toast.makeText(
                this,
                getString(if (checked) R.string.performance_mode_on else R.string.performance_mode_off),
                Toast.LENGTH_LONG,
            ).show()
        }

        for (model in ModelCatalog.all) {
            val item = ItemModelBinding.inflate(LayoutInflater.from(this), binding.modelList, false)
            item.modelTitle.text = model.title
            item.modelRecommended.text = getString(R.string.models_recommended_for, model.recommendedFor)
            item.modelSize.text = getString(R.string.models_size, model.totalMb)
            item.modelDescription.text = model.description
            binding.modelList.addView(item.root)
            val row = Row(model, item, ModelDownloadWorker.uniqueWorkName(model.id))
            rows.add(row)
            item.modelAction.setOnClickListener { onAction(row) }
            bindRow(row)
        }
        refreshStorage()
    }

    override fun onResume() {
        super.onResume()
        binding.backendInfo.text = BackendPolicy.resolve(this).summary
        refreshStorage()
        handler.removeCallbacks(poll)
        handler.post(poll)
    }

    override fun onPause() {
        super.onPause()
        handler.removeCallbacks(poll)
    }

    override fun onDestroy() {
        handler.removeCallbacks(poll)
        super.onDestroy()
    }

    private fun refreshStorage() {
        val stat = StatFs(filesDir.path)
        val freeMb = stat.availableBytes / (1024L * 1024L)
        binding.storageInfo.text = getString(R.string.models_storage, freeMb)
    }

    private fun onAction(row: Row) {
        when (row.action) {
            Action.DOWNLOAD, Action.RETRY -> startDownload(row)
            Action.CANCEL -> {
                WorkManager.getInstance(this).cancelUniqueWork(row.workName)
                Toast.makeText(this, getString(R.string.models_cancelled, row.model.title), Toast.LENGTH_SHORT).show()
            }
            Action.DELETE -> confirmDelete(row)
        }
    }

    private fun startDownload(row: Row) {
        val needed = row.model.totalBytes
        val stat = StatFs(filesDir.path)
        if (stat.availableBytes < needed + 64L * 1024L * 1024L) {
            val freeMb = stat.availableBytes / (1024L * 1024L)
            Toast.makeText(
                this,
                getString(R.string.models_not_enough_space, row.model.totalMb, freeMb),
                Toast.LENGTH_LONG,
            ).show()
            return
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            // The download proceeds even if the notification permission is denied; the
            // foreground service is still shown in the system task manager.
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), REQ_NOTIFICATIONS)
        }
        val request = OneTimeWorkRequestBuilder<ModelDownloadWorker>()
            .setInputData(workDataOf(ModelDownloadWorker.KEY_MODEL_ID to row.model.id))
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .addTag("model-download")
            .build()
        WorkManager.getInstance(this).enqueueUniqueWork(
            row.workName,
            ExistingWorkPolicy.KEEP,
            request,
        )
        Toast.makeText(this, getString(R.string.models_started, row.model.title), Toast.LENGTH_SHORT).show()
        refreshStates()
    }

    private fun confirmDelete(row: Row) {
        if (row.running) {
            Toast.makeText(this, R.string.models_delete_while_running, Toast.LENGTH_SHORT).show()
            return
        }
        AlertDialog.Builder(this)
            .setTitle(getString(R.string.models_delete_title, row.model.title))
            .setMessage(R.string.models_delete_message)
            .setPositiveButton(R.string.models_delete_yes) { _, _ ->
                ModelCatalog.delete(this, row.model.id)
                row.error = null
                bindRow(row)
                refreshStates()
            }
            .setNegativeButton(R.string.models_delete_no, null)
            .show()
    }

    private fun refreshStates() {
        val wm = WorkManager.getInstance(this)
        for (row in rows) {
            val future = wm.getWorkInfosForUniqueWork(row.workName)
            future.addListener({
                val infos = runCatching { future.get() }.getOrNull().orEmpty()
                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    val latest = infos.lastOrNull()
                    applyWorkState(row, latest)
                }
            }, { command -> command.run() })
        }
    }

    private fun applyWorkState(row: Row, info: WorkInfo?) {
        val state = info?.state
        row.running = state == WorkInfo.State.RUNNING || state == WorkInfo.State.ENQUEUED || state == WorkInfo.State.BLOCKED
        when (state) {
            WorkInfo.State.RUNNING -> {
                row.progress = info.progress.getInt(ModelDownloadWorker.KEY_PERCENT, row.progress)
                row.error = null
                row.action = Action.CANCEL
                row.item.modelProgress.progress = row.progress
                row.item.modelStatus.text = getString(R.string.models_downloading, row.progress)
                row.item.modelAction.text = getString(R.string.models_cancel)
            }
            WorkInfo.State.ENQUEUED, WorkInfo.State.BLOCKED -> {
                row.action = Action.CANCEL
                row.item.modelStatus.setText(R.string.models_waiting_network)
                row.item.modelAction.text = getString(R.string.models_cancel)
            }
            WorkInfo.State.FAILED -> {
                row.running = false
                row.error = info.outputData.getString(ModelDownloadWorker.KEY_ERROR) ?: "unknown error"
                row.action = Action.RETRY
                row.item.modelProgress.progress = 0
                row.item.modelStatus.text = getString(R.string.models_failed, row.error)
                row.item.modelAction.text = getString(R.string.models_retry)
            }
            WorkInfo.State.CANCELLED -> {
                row.running = false
                row.action = if (ModelCatalog.isDownloaded(this, row.model.id)) Action.DELETE else Action.DOWNLOAD
                bindRow(row)
            }
            WorkInfo.State.SUCCEEDED -> {
                row.running = false
                row.error = null
                if (ModelCatalog.isDownloaded(this, row.model.id)) {
                    row.action = Action.DELETE
                    row.item.modelProgress.progress = 100
                    row.item.modelStatus.setText(R.string.models_downloaded)
                    row.item.modelAction.text = getString(R.string.models_delete)
                } else {
                    row.action = Action.RETRY
                    row.item.modelProgress.progress = 0
                    row.item.modelStatus.setText(R.string.models_incomplete)
                    row.item.modelAction.text = getString(R.string.models_retry)
                }
            }
            else -> {
                row.running = false
                bindRow(row)
            }
        }
    }

    /** Idle state: show whether the model is downloaded or available to download. */
    private fun bindRow(row: Row) {
        val downloaded = ModelCatalog.isDownloaded(this, row.model.id)
        if (downloaded) {
            row.action = Action.DELETE
            row.item.modelProgress.progress = 100
            row.item.modelStatus.setText(R.string.models_downloaded)
            row.item.modelAction.text = getString(R.string.models_delete)
        } else {
            row.action = if (row.error != null) Action.RETRY else Action.DOWNLOAD
            row.item.modelProgress.progress = 0
            row.item.modelStatus.text = if (row.error != null) {
                getString(R.string.models_failed, row.error)
            } else {
                getString(R.string.models_not_downloaded)
            }
            row.item.modelAction.text = getString(
                if (row.error != null) R.string.models_retry else R.string.models_download,
            )
        }
    }

    private companion object {
        const val REQ_NOTIFICATIONS = 71
    }
}
