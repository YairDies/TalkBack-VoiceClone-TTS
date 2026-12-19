// SPDX-License-Identifier: Apache-2.0
package com.talkbackvoiceclone.tts

import android.content.Context
import android.util.Log
import com.google.ai.edge.litert.Accelerator
import com.google.ai.edge.litert.CompiledModel
import com.talkbackvoiceclone.tts.audio8.Audio8Engine
import com.talkbackvoiceclone.tts.audio8.ReferenceAudio
import java.io.File
import java.util.Locale
import kotlin.math.ceil
import kotlin.math.min

/**
 * Turns a 10 s microphone take into an Audio8 voice profile.
 *
 * This deliberately loads only the codec encoder graph (about 419 MB), not the two
 * autoregressive graphs. The graph is closed immediately after the encode so the
 * recording screen does not keep the full TTS engine resident.
 */
object VoiceProfileRegistrar {
    private const val TAG = "VoiceCloneRegistrar"

    data class Result(
        val profile: VoiceProfile,
        val createMs: Double,
        val encodeMs: Double,
        val closeMs: Double,
        val recordedSeconds: Double,
        val keptSeconds: Double,
        val frames: Int,
    )

    fun register(
        context: Context,
        rawAudio: FloatArray,
        transcript: String,
        locale: Locale,
        guideText: String,
    ): Result {
        require(transcript.isNotBlank()) { "the voice transcript is empty" }
        val kept = ReferenceAudio.normalize(ReferenceAudio.trimSilence(rawAudio, Audio8Engine.SR))
        require(kept.size >= Audio8Engine.SR) {
            "recording too short: read the whole guide sentence, then stop and save"
        }
        val modelDir = ModelStore.ensureEncoderModel(context)
        val threads = BackendPolicy.detect().threads

        val t0 = System.nanoTime()
        var model: CompiledModel? = null
        var input: com.google.ai.edge.litert.TensorBuffer? = null
        var output: com.google.ai.edge.litert.TensorBuffer? = null
        try {
            val options = CompiledModel.Options(Accelerator.CPU)
            options.cpuOptions = CompiledModel.CpuOptions(threads, null, null)
            model = CompiledModel.create(
                File(modelDir, Audio8Engine.ENCODER).absolutePath,
                options,
                null,
            )
            val createMs = (System.nanoTime() - t0) / 1e6
            val inBuf = model.createInputBuffer("audio", "encode")
            val outBuf = model.createOutputBuffer("codes", "encode")
            input = inBuf
            output = outBuf
            val inputSamples = FloatArray(Audio8Engine.ENC_SAMPLES)
            val n = min(kept.size, Audio8Engine.ENC_SAMPLES)
            System.arraycopy(kept, 0, inputSamples, 0, n)
            inBuf.writeFloat(inputSamples)

            val e0 = System.nanoTime()
            model.run(mapOf("audio" to inBuf), mapOf("codes" to outBuf), "encode")
            val encodeMs = (System.nanoTime() - e0) / 1e6
            val raw = outBuf.readInt()
            val frames = ceil(n / Audio8Engine.FRAME.toDouble()).toInt().coerceAtMost(Audio8Engine.ENC_FRAMES)
            val codes = Array(Audio8Engine.NUM_CB) { q ->
                IntArray(frames) { raw[q * Audio8Engine.ENC_FRAMES + it] }
            }
            val profile = VoiceProfileStore.saveUserVoice(
                context = context,
                codes = codes,
                transcript = transcript,
                audio = kept,
                locale = locale,
                guideText = guideText,
            )
            val c0 = System.nanoTime()
            input.close(); input = null
            output.close(); output = null
            model.close(); model = null
            val closeMs = (System.nanoTime() - c0) / 1e6
            Log.i(TAG, "REGISTERED frames=" + frames + " recorded_s=" +
                String.format(Locale.US, "%.2f", rawAudio.size / Audio8Engine.SR.toDouble()) +
                " kept_s=" + String.format(Locale.US, "%.2f", kept.size / Audio8Engine.SR.toDouble()) +
                " create_ms=" + String.format(Locale.US, "%.1f", createMs) +
                " encode_ms=" + String.format(Locale.US, "%.1f", encodeMs) +
                " close_ms=" + String.format(Locale.US, "%.1f", closeMs))
            return Result(
                profile = profile,
                createMs = createMs,
                encodeMs = encodeMs,
                closeMs = closeMs,
                recordedSeconds = rawAudio.size / Audio8Engine.SR.toDouble(),
                keptSeconds = kept.size / Audio8Engine.SR.toDouble(),
                frames = frames,
            )
        } finally {
            runCatching { input?.close() }
            runCatching { output?.close() }
            runCatching { model?.close() }
        }
    }
}
