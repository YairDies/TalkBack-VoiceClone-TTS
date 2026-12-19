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
 * Turns a 10-30 s recording or uploaded file into a voice profile.
 *
 * The source-rate reference WAV and the user-provided exact transcript are always saved.
 * MOSS-TTS-Nano encodes its own 48 kHz codes from that WAV inside the TTS service. If the
 * optional Audio8 backend is installed, Audio8 codes are also produced here from the
 * first 10.03 s (resampled to 44.1 kHz when needed).
 *
 * Validation is non-negotiable: the transcript must not be blank and the reference must
 * be between [ReferenceRules.MIN_SECONDS] and [ReferenceRules.MAX_SECONDS].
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
        sampleRate: Int = Audio8Engine.SR,
    ): Result {
        val refText = transcript.trim()
        require(refText.isNotBlank()) {
            "La transcripción de la referencia (ref_text) es obligatoria para clonar la voz."
        }
        require(sampleRate > 0) { "Frecuencia de muestreo inválida." }
        val kept = ReferenceAudio.normalize(ReferenceAudio.trimSilence(rawAudio, sampleRate))
        val validation = ReferenceRules.validate(kept.size, sampleRate)
        require(validation.ok) { validation.message ?: "La referencia no cumple la duración requerida (10-30 s)." }
        val recordedSeconds = rawAudio.size.toDouble() / sampleRate
        val keptSeconds = kept.size.toDouble() / sampleRate

        if (!ModelStore.encoderAvailable(context)) {
            val profile = VoiceProfileStore.saveUserVoice(
                context = context,
                codes = null,
                transcript = refText,
                audio = kept,
                sampleRate = sampleRate,
                locale = locale,
                guideText = guideText,
            )
            Log.i(
                TAG,
                "REGISTERED reference_only recorded_s=" + fmt(recordedSeconds) +
                    " kept_s=" + fmt(keptSeconds) + " rate=" + sampleRate + " audio8=false ref_text_chars=" + refText.length,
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
            // Audio8's encoder takes 44.1 kHz mono audio and only the first 10.03 s.
            val audio44 = if (sampleRate == Audio8Engine.SR) kept else resampleLinear(kept, sampleRate, Audio8Engine.SR)
            val inputSamples = FloatArray(Audio8Engine.ENC_SAMPLES)
            val n = min(audio44.size, Audio8Engine.ENC_SAMPLES)
            System.arraycopy(audio44, 0, inputSamples, 0, n)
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
                transcript = refText,
                audio = kept,
                sampleRate = sampleRate,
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
                    " kept_s=" + fmt(keptSeconds) + " rate=" + sampleRate + " create_ms=" + fmt(createMs) +
                    " encode_ms=" + fmt(encodeMs) + " close_ms=" + fmt(closeMs) +
                    " audio8=true ref_text_chars=" + refText.length,
            )
            return Result(profile, createMs, encodeMs, closeMs, recordedSeconds, keptSeconds, frames, true)
        } finally {
            runCatching { input?.close() }
            runCatching { output?.close() }
            runCatching { model?.close() }
        }
    }

    private fun resampleLinear(input: FloatArray, fromRate: Int, toRate: Int): FloatArray {
        if (fromRate == toRate || input.isEmpty()) return input
        val outLen = (input.size.toLong() * toRate / fromRate).toInt().coerceAtLeast(1)
        val out = FloatArray(outLen)
        val step = fromRate.toDouble() / toRate
        for (i in 0 until outLen) {
            val pos = i * step
            val i0 = pos.toInt()
            val i1 = min(i0 + 1, input.size - 1)
            val frac = (pos - i0).toFloat()
            out[i] = input[i0] * (1f - frac) + input[i1] * frac
        }
        return out
    }

    private fun fmt(v: Double): String = String.format(Locale.US, "%.2f", v)
}
