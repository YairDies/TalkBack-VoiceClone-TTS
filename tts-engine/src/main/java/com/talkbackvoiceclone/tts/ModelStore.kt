// SPDX-License-Identifier: Apache-2.0
package com.talkbackvoiceclone.tts

import android.content.Context
import android.util.Log
import com.talkbackvoiceclone.tts.audio8.Audio8Engine
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile

/**
 * Materializes the large LiteRT model files from the APK's assets into app-private storage.
 *
 * LiteRT CompiledModel needs a real file path, so assets are copied once to
 * [Context.getFilesDir]/audio8/models. The files are intentionally excluded from git
 * (see .gitignore and scripts/fetch-audio8-assets.*). A file is skipped when its size
 * already matches the expected size, which lets a developer pre-push files with adb.
 *
 * The copy is guarded by a process-local monitor and a cross-process file lock because
 * the UI process records voices (encoder only) while the TTS service may install the
 * complete model at the same time.
 */
object ModelStore {
    private const val TAG = "VoiceCloneModelStore"
    const val ASSET_DIR = "audio8"
    const val TOKENIZER = "tokenizer.json"

    val MODEL_FILES: List<String> = listOf(
        Audio8Engine.SLOW,
        Audio8Engine.FAST,
        Audio8Engine.CODEC_GPU_128,
        Audio8Engine.CODEC_GPU_192,
        Audio8Engine.ENCODER,
        TOKENIZER,
    )

    private val expectedBytes: Map<String, Long> = mapOf(
        Audio8Engine.SLOW to 558_303_696L,
        Audio8Engine.FAST to 67_780_320L,
        Audio8Engine.CODEC_GPU_128 to 261_633_152L,
        Audio8Engine.CODEC_GPU_192 to 261_829_760L,
        Audio8Engine.ENCODER to 419_269_280L,
        TOKENIZER to 12_217_872L,
    )

    class MissingModelAssets(val names: List<String>) : IllegalStateException(
        "Model assets missing from the APK: " + names.joinToString(", ") +
            ". Run scripts/fetch-audio8-assets.ps1 (Windows) or .sh (Linux/macOS) and rebuild.",
    )

    fun modelDir(context: Context): File =
        File(File(context.filesDir, "audio8"), "models").apply { mkdirs() }

    fun modelFile(context: Context, name: String): File = File(modelDir(context), name)

    fun cacheDir(context: Context): File = File(File(context.cacheDir, "audio8"), "xnnpack").apply { mkdirs() }

    /** Copies [names] if their sizes do not match; returns the model directory. */
    @Synchronized
    fun ensureModels(
        context: Context,
        names: List<String> = MODEL_FILES,
        onProgress: ((file: String, index: Int, total: Int) -> Unit)? = null,
    ): File {
        val assetNames = context.assets.list(ASSET_DIR)?.toSet().orEmpty()
        val missing = names.filter { it !in assetNames }
        if (missing.isNotEmpty()) throw MissingModelAssets(missing)

        val dir = modelDir(context)
        val lockParent = File(context.filesDir, "audio8").apply { mkdirs() }
        RandomAccessFile(File(lockParent, ".models.lock"), "rw").use { raf ->
            raf.channel.lock().use {
                names.forEachIndexed { index, name ->
                    val target = File(dir, name)
                    val expected = expectedBytes[name]
                        ?: throw IllegalArgumentException("Unknown model file: " + name)
                    if (target.isFile && target.length() == expected) {
                        onProgress?.invoke(name, index, names.size)
                        return@forEachIndexed
                    }
                    Log.i(TAG, "MODEL_INSTALL start=" + name + " expected_bytes=" + expected)
                    val tmp = File(dir, name + ".part")
                    if (tmp.exists()) tmp.delete()
                    try {
                        context.assets.open(ASSET_DIR + "/" + name).use { input ->
                            tmp.outputStream().use { output -> input.copyTo(output, 1 shl 20) }
                        }
                        if (tmp.length() != expected) {
                            throw IOException("Asset " + name + " copied " + tmp.length() + " bytes, expected " + expected)
                        }
                        if (target.exists() && !target.delete()) {
                            throw IOException("Could not replace " + target.path)
                        }
                        if (!tmp.renameTo(target)) throw IOException("Could not move " + tmp.path + " to " + target.path)
                        Log.i(TAG, "MODEL_INSTALL done=" + name + " bytes=" + expected)
                    } finally {
                        if (tmp.exists()) tmp.delete()
                    }
                    onProgress?.invoke(name, index, names.size)
                }
            }
        }
        return dir
    }

    /** The recording screen only needs the codec encoder graph. */
    fun ensureEncoderModel(context: Context): File =
        ensureModels(context, listOf(Audio8Engine.ENCODER))
}
