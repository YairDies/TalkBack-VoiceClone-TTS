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
 * Turns a 10 s microphone take into a voice profile.
 *
 * The reference WAV and its transcript are always saved; MOSS-TTS-Nano encodes those
 * codes later inside the TTS service using its own codec. If the optional Audio8 model
 * (and its encoder graph) has been downloaded, Audio8 codes are also produced here so the
 * Audio8 backend can use the same profile. Only the encoder graph is loaded, and it is
 * closed immediately after the encode.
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
        val audio8Encoded: Boolean,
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
        val recordedSeconds = rawAudio.size / Audio8Engine.SR.toDouble()
        val keptSeconds = kept.size / Audio8Engine.SR.toDouble()

        if (!ModelStore.encoderAvailable(context)) {
            val profile = VoiceProfileStore.saveUserVoice(
                context = context,
                codes = null,
                transcript = transcript,
                audio = kept,
                locale = locale,
                guideText = guideText,
            )
            Log.i(
                TAG,
                "REGISTERED reference_only recorded_s=" + fmt(recordedSeconds) +
                    " kept_s=" + fmt(keptSeconds) + " audio8=false",
            )
            return Result(profile, 0.0, 0.0, 0.0, recordedSeconds, keptSeconds, 0, false)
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
            Log.i(
                TAG,
                "REGISTERED frames=" + frames + " recorded_s=" + fmt(recordedSeconds) +
                    " kept_s=" + fmt(keptSeconds) + " create_ms=" + fmt(createMs) +
                    " encode_ms=" + fmt(encodeMs) + " close_ms=" + fmt(closeMs) + " audio8=true",
            )
            return Result(profile, createMs, encodeMs, closeMs, recordedSeconds, keptSeconds, frames, true)
        } finally {
            runCatching { input?.close() }
            runCatching { output?.close() }
            runCatching { model?.close() }
        }
    }

    private fun fmt(v: Double): String = String.format(Locale.US, "%.2f", v)
}
