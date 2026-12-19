// SPDX-License-Identifier: Apache-2.0
package com.talkbackvoiceclone.tts

import android.content.Context
import android.util.Log
import com.talkbackvoiceclone.tts.audio8.Audio8Engine
import com.talkbackvoiceclone.tts.model.ModelCatalog
import java.io.File

/**
 * Access to the downloadable Audio8-TTS LiteRT files.
 *
 * The large graphs are no longer copied from APK assets: the configuration app downloads
 * them into filesDir/models/audio8-tts/ (ModelCatalog.AUDIO8). Only small support assets
 * (prompt constants, GPU check reference and bundled voice tables) remain in the APK.
 */
object ModelStore {
    private const val TAG = "VoiceCloneModelStore"
    const val TOKENIZER = "tokenizer.json"

    val MODEL_FILES: List<String> = listOf(
        Audio8Engine.SLOW,
        Audio8Engine.FAST,
        Audio8Engine.CODEC_GPU_128,
        Audio8Engine.CODEC_GPU_192,
        Audio8Engine.ENCODER,
        TOKENIZER,
    )

    private val expectedBytes: Map<String, Long> = ModelCatalog.AUDIO8.files.associate { it.name to it.bytes }

    class MissingModelAssets(val names: List<String>) : IllegalStateException(
        "Audio8 model is not downloaded: " + names.joinToString(", ") +
            ". Open Model Manager in the app and download Audio8-TTS-Realistic first.",
    )

    fun modelDir(context: Context): File = ModelCatalog.modelDir(context, ModelCatalog.AUDIO8_ID)

    fun modelFile(context: Context, name: String): File = File(modelDir(context), name)

    fun cacheDir(context: Context): File = File(File(context.cacheDir, "audio8"), "xnnpack").apply { mkdirs() }

    fun isAvailable(context: Context, names: List<String> = MODEL_FILES): Boolean {
        val dir = modelDir(context)
        return names.all { name ->
            val expected = expectedBytes[name] ?: return@all false
            val f = File(dir, name)
            f.isFile && f.length() == expected
        }
    }

    fun encoderAvailable(context: Context): Boolean {
        val f = modelFile(context, Audio8Engine.ENCODER)
        val expected = expectedBytes[Audio8Engine.ENCODER] ?: return false
        return f.isFile && f.length() == expected
    }

    /**
     * Verifies that the Audio8 files are present with the expected sizes; returns the
     * model directory. The downloader already verified their SHA-256 values.
     */
    @Synchronized
    fun ensureModels(
        context: Context,
        names: List<String> = MODEL_FILES,
        onProgress: ((file: String, index: Int, total: Int) -> Unit)? = null,
    ): File {
        val dir = modelDir(context)
        val missing = names.filter { name ->
            val expected = expectedBytes[name]
            if (expected == null) {
                Log.e(TAG, "Unknown Audio8 model file: " + name)
                true
            } else {
                val f = File(dir, name)
                !f.isFile || f.length() != expected
            }
        }
        if (missing.isNotEmpty()) throw MissingModelAssets(missing)
        names.forEachIndexed { i, n -> onProgress?.invoke(n, i, names.size) }
        return dir
    }

    /** The recording screen can encode Audio8 codes only when its encoder graph is downloaded. */
    fun ensureEncoderModel(context: Context): File {
        val file = modelFile(context, Audio8Engine.ENCODER)
        val expected = expectedBytes[Audio8Engine.ENCODER]
        if (!file.isFile || (expected != null && file.length() != expected)) {
            throw MissingModelAssets(listOf(Audio8Engine.ENCODER))
        }
        return modelDir(context)
    }
}
