// SPDX-License-Identifier: Apache-2.0
package com.talkbackvoiceclone.tts.model

import android.content.Context
import android.util.Log
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.concurrent.CancellationException

/**
 * Resumable HTTP downloader with SHA-256 verification.
 *
 * Each file is written to <name>.part. A partial file is resumed with an HTTP Range
 * request when the server supports it; if the server answers with the whole file the
 * partial file is discarded and the download restarts. A file is moved into place only
 * after its size and SHA-256 match the catalog.
 */
object ModelDownloader {
    private const val TAG = "ModelDownloader"
    private const val BUFFER_BYTES = 64 * 1024
    private const val CONNECT_TIMEOUT_MS = 15_000
    private const val READ_TIMEOUT_MS = 30_000
    private const val MAX_REDIRECTS = 6

    class VerificationException(message: String) : IOException(message)

    /** Downloads all missing files of [model] and returns its directory. */
    fun download(
        context: Context,
        model: ModelCatalog.ModelInfo,
        onProgress: (bytesDone: Long, bytesTotal: Long) -> Unit = { _, _ -> },
        isCancelled: () -> Boolean = { false },
    ): File {
        val dir = ModelCatalog.modelDir(context, model.id)
        val total = model.totalBytes
        var completed = 0L
        for (file in model.files) {
            if (isCancelled()) throw CancellationException("download cancelled")
            val target = File(dir, file.name)
            if (target.isFile && target.length() == file.bytes && sha256(target) == file.sha256) {
                completed += file.bytes
                onProgress(completed, total)
                continue
            }
            if (target.exists()) target.delete()
            val part = File(dir, file.name + ".part")
            if (part.exists() && part.length() > file.bytes) part.delete()
            if (part.exists() && part.length() == file.bytes && sha256(part) == file.sha256) {
                if (target.exists()) target.delete()
                if (!part.renameTo(target)) throw IOException("Could not move " + part.name)
                completed += file.bytes
                onProgress(completed, total)
                continue
            }

            Log.i(TAG, "DOWNLOAD start " + file.name + " bytes=" + file.bytes + " have=" + part.length())
            val base = completed
            downloadRangeResumable(
                url = file.url,
                part = part,
                expectedBytes = file.bytes,
                onProgress = { current -> onProgress(base + minOf(current, file.bytes), total) },
                isCancelled = isCancelled,
            )
            val actualSize = part.length()
            if (actualSize != file.bytes) {
                part.delete()
                throw VerificationException(file.name + ": size " + actualSize + " != " + file.bytes)
            }
            val digest = sha256(part)
            if (digest != file.sha256) {
                part.delete()
                throw VerificationException(file.name + ": SHA-256 mismatch, got " + digest)
            }
            if (target.exists()) target.delete()
            if (!part.renameTo(target)) throw IOException("Could not move " + part.name + " to " + target.name)
            completed += file.bytes
            onProgress(completed, total)
            Log.i(TAG, "DOWNLOAD done " + file.name + " bytes=" + file.bytes + " sha256=" + digest)
        }
        return dir
    }

    private fun downloadRangeResumable(
        url: String,
        part: File,
        expectedBytes: Long,
        onProgress: (Long) -> Unit,
        isCancelled: () -> Boolean,
    ) {
        var existing = if (part.isFile) part.length() else 0L
        if (existing == expectedBytes) {
            onProgress(existing)
            return
        }
        if (existing > expectedBytes) {
            part.delete()
            existing = 0L
        }
        onProgress(existing)

        var redirects = 0
        var currentUrl = url
        while (true) {
            if (isCancelled()) throw CancellationException("download cancelled")
            val connection = URL(currentUrl).openConnection() as HttpURLConnection
            connection.instanceFollowRedirects = false
            connection.connectTimeout = CONNECT_TIMEOUT_MS
            connection.readTimeout = READ_TIMEOUT_MS
            connection.setRequestProperty("User-Agent", "TalkBack-VoiceClone-TTS/0.3")
            connection.setRequestProperty("Accept", "*/*")
            if (existing > 0) connection.setRequestProperty("Range", "bytes=" + existing + "-")
            try {
                connection.connect()
                val code = connection.responseCode
                if (code in 300..399) {
                    val location = connection.getHeaderField("Location")
                    if (location.isNullOrBlank()) throw IOException("Redirect without Location")
                    redirects++
                    if (redirects > MAX_REDIRECTS) throw IOException("Too many redirects")
                    currentUrl = URL(URL(currentUrl), location).toString()
                    connection.disconnect()
                    continue
                }
                if (code == HttpURLConnection.HTTP_NOT_FOUND) throw IOException("404 for " + currentUrl)
                if (code == 416 && existing == expectedBytes) return
                if (code != HttpURLConnection.HTTP_OK && code != HttpURLConnection.HTTP_PARTIAL) {
                    throw IOException("HTTP " + code + " for " + currentUrl)
                }
                val append = code == HttpURLConnection.HTTP_PARTIAL && existing > 0
                if (!append) existing = 0L
                RandomAccessFile(part, "rw").use { raf ->
                    raf.setLength(existing)
                    raf.seek(existing)
                    connection.inputStream.use { input ->
                        val buffer = ByteArray(BUFFER_BYTES)
                        var written = existing
                        while (true) {
                            if (isCancelled()) throw CancellationException("download cancelled")
                            val n = input.read(buffer)
                            if (n < 0) break
                            if (n == 0) continue
                            raf.write(buffer, 0, n)
                            written += n
                            if (written > expectedBytes) {
                                throw IOException("Server sent more bytes than expected for " + currentUrl)
                            }
                            onProgress(written)
                        }
                    }
                }
                return
            } finally {
                connection.disconnect()
            }
        }
    }

    fun sha256(file: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(BUFFER_BYTES)
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                md.update(buffer, 0, n)
            }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }
}
