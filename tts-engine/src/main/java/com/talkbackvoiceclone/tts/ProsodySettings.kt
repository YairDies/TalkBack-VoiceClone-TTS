// SPDX-License-Identifier: Apache-2.0
package com.talkbackvoiceclone.tts

import android.content.Context
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

enum class VoiceEmotion(val id: String) {
    NEUTRAL("neutral"),
    WARM("warm"),
    LIVELY("lively"),
    SERIOUS("serious"),
    SOFT("soft"),
}

/**
 * Prosodic style. The ONNX MOSS-TTS-Nano graphs do not expose emotion/prosody inputs, so
 * these values are applied acoustically after the codec (pitch shift, time scaling and
 * volume) and logged for future graph support. MOSS controls prosody, not acted emotion.
 */
data class ProsodyHint(
    val emotion: VoiceEmotion = VoiceEmotion.NEUTRAL,
    val valence: Float = 0f,
    val arousal: Float = 0f,
    val intensity: Float = 0f,
    val rate: Float = 1f,
    val pitch: Float = 1f,
    val volume: Float = 1f,
) {
    val isNeutral: Boolean
        get() = abs(rate - 1f) < 0.005f && abs(pitch - 1f) < 0.005f && abs(volume - 1f) < 0.005f
}

object ProsodyPresets {
    data class Preset(
        val emotion: VoiceEmotion,
        val valence: Float,
        val arousal: Float,
        val intensity: Float,
        val rate: Float,
        val pitch: Float,
        val volume: Float,
    )

    const val MIN_RATE = 0.8f
    const val MAX_RATE = 1.2f
    const val MIN_PITCH = 0.8f
    const val MAX_PITCH = 1.2f

    private val presets = mapOf(
        VoiceEmotion.NEUTRAL to Preset(VoiceEmotion.NEUTRAL, 0f, 0f, 0f, 1.0f, 1.0f, 1.0f),
        VoiceEmotion.WARM to Preset(VoiceEmotion.WARM, 0.6f, 0.25f, 0.4f, 0.96f, 0.98f, 1.0f),
        VoiceEmotion.LIVELY to Preset(VoiceEmotion.LIVELY, 0.5f, 0.75f, 0.7f, 1.08f, 1.04f, 1.05f),
        VoiceEmotion.SERIOUS to Preset(VoiceEmotion.SERIOUS, -0.2f, 0.2f, 0.5f, 0.94f, 0.96f, 1.0f),
        VoiceEmotion.SOFT to Preset(VoiceEmotion.SOFT, 0.3f, -0.2f, 0.3f, 0.9f, 1.0f, 0.9f),
    )

    fun preset(emotion: VoiceEmotion): Preset = presets[emotion] ?: presets.getValue(VoiceEmotion.NEUTRAL)

    fun clampRate(v: Float): Float = v.coerceIn(MIN_RATE, MAX_RATE)

    fun clampPitch(v: Float): Float = v.coerceIn(MIN_PITCH, MAX_PITCH)

    /** Emotion label plus optional user rate/pitch overrides. */
    fun hint(emotion: VoiceEmotion, rate: Float = Float.NaN, pitch: Float = Float.NaN): ProsodyHint {
        val p = preset(emotion)
        return ProsodyHint(
            emotion = emotion,
            valence = p.valence,
            arousal = p.arousal,
            intensity = p.intensity,
            rate = clampRate(if (rate.isNaN()) p.rate else rate),
            pitch = clampPitch(if (pitch.isNaN()) p.pitch else pitch),
            volume = p.volume,
        )
    }

    fun withEmotion(hint: ProsodyHint, emotion: VoiceEmotion): ProsodyHint = hint(emotion)

    fun withSliders(hint: ProsodyHint, rate: Float, pitch: Float): ProsodyHint =
        hint(hint.emotion, rate, pitch)
}

/** Persistent user selection shown in the "Estilo de voz" screen. */
class ProsodyPreferences(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun load(): ProsodyHint {
        val emotion = runCatching { VoiceEmotion.valueOf(prefs.getString(KEY_EMOTION, VoiceEmotion.NEUTRAL.name) ?: "NEUTRAL") }
            .getOrDefault(VoiceEmotion.NEUTRAL)
        val preset = ProsodyPresets.preset(emotion)
        val rate = ProsodyPresets.clampRate(prefs.getFloat(KEY_RATE, preset.rate))
        val pitch = ProsodyPresets.clampPitch(prefs.getFloat(KEY_PITCH, preset.pitch))
        return ProsodyPresets.hint(emotion, rate, pitch)
    }

    fun save(hint: ProsodyHint) {
        prefs.edit()
            .putString(KEY_EMOTION, hint.emotion.name)
            .putFloat(KEY_RATE, ProsodyPresets.clampRate(hint.rate))
            .putFloat(KEY_PITCH, ProsodyPresets.clampPitch(hint.pitch))
            .apply()
    }

    private companion object {
        const val PREFS = "voiceclone_prosody"
        const val KEY_EMOTION = "emotion"
        const val KEY_RATE = "rate"
        const val KEY_PITCH = "pitch"
    }
}

/**
 * Post-processes mono PCM chunks. pitch != 1 is a resample (pitch and duration change);
 * rate is then corrected with WSOLA time scaling so rate and pitch can be set
 * independently. Neutral settings return the input untouched (no artifacts, no cost).
 *
 * This is acoustic prosody shaping, not acted emotion. Chunks are processed
 * independently to preserve streaming/TTFA; a 3 ms edge fade hides the chunk seam, which
 * is a documented trade-off of the streaming path.
 */
object ProsodyProcessor {
    fun process(samples: FloatArray, sampleRate: Int, hint: ProsodyHint): FloatArray {
        if (hint.isNeutral || samples.isEmpty() || sampleRate <= 0) return samples
        var work = samples
        if (abs(hint.pitch - 1f) >= 0.005f) {
            work = resamplePitch(work, hint.pitch)
        }
        val targetLength = (samples.size / hint.rate).roundToInt().coerceAtLeast(1)
        if (abs(work.size - targetLength) > 1 && work.size > 256) {
            work = wsola(work, targetLength)
        }
        if (abs(hint.volume - 1f) >= 0.005f) {
            for (i in work.indices) work[i] = (work[i] * hint.volume).coerceIn(-1f, 1f)
        }
        // Very short edge fades hide the discontinuity between independently stretched
        // streaming chunks without an audible periodic dip (3 ms at 48 kHz).
        val fade = min(sampleRate * 3 / 1000, work.size / 2)
        if (fade > 1) {
            for (i in 0 until fade) {
                val gain = i.toFloat() / fade
                work[i] *= gain
                work[work.size - 1 - i] *= gain
            }
        }
        return work
    }

    private fun resamplePitch(input: FloatArray, pitch: Float): FloatArray {
        val outLen = max(1, (input.size / pitch).roundToInt())
        val out = FloatArray(outLen)
        for (i in 0 until outLen) {
            val pos = i * pitch.toDouble()
            val i0 = pos.toInt().coerceIn(0, input.size - 1)
            val i1 = min(i0 + 1, input.size - 1)
            val frac = (pos - i0).toFloat()
            out[i] = input[i0] * (1f - frac) + input[i1] * frac
        }
        return out
    }

    private fun wsola(input: FloatArray, targetLength: Int): FloatArray {
        val frame = 1920 // 40 ms at 48 kHz
        val hop = frame / 2
        val overlap = frame - hop
        if (input.size < frame || targetLength < frame) {
            // Too short for overlap-add: linear resample to the target length.
            val out = FloatArray(targetLength)
            val ratio = input.size.toDouble() / targetLength
            for (i in 0 until targetLength) {
                val pos = i * ratio
                val i0 = pos.toInt().coerceIn(0, input.size - 1)
                val i1 = min(i0 + 1, input.size - 1)
                val frac = (pos - i0).toFloat()
                out[i] = input[i0] * (1f - frac) + input[i1] * frac
            }
            return out
        }
        val timeScale = targetLength.toDouble() / input.size
        val analysisHop = max(1, (hop / timeScale).roundToInt())
        val delta = 480 // +/- 10 ms search
        val window = FloatArray(frame) { n ->
            (0.5 - 0.5 * cos(2.0 * PI * n / (frame - 1))).toFloat()
        }
        val out = FloatArray(targetLength + frame)
        var outPos = 0
        var nominalIn = 0
        var first = true
        while (outPos < targetLength) {
            var inPos = nominalIn
            if (!first) {
                var bestScore = Double.NEGATIVE_INFINITY
                var bestPos = nominalIn
                val lo = max(0, nominalIn - delta)
                val hi = min(input.size - frame, nominalIn + delta)
                if (hi >= lo) {
                    for (cand in lo..hi) {
                        var dot = 0.0
                        var norm = 0.0
                        for (n in 0 until overlap) {
                            val a = input[cand + n]
                            val b = out[outPos + n]
                            dot += a * b
                            norm += a * a
                        }
                        val score = if (norm > 1e-9) dot / kotlin.math.sqrt(norm) else 0.0
                        if (score > bestScore) {
                            bestScore = score
                            bestPos = cand
                        }
                    }
                }
                inPos = bestPos
            }
            val available = min(frame, input.size - inPos)
            if (available <= 0) break
            for (n in 0 until available) {
                val o = outPos + n
                if (o < out.size) out[o] += input[inPos + n] * window[n]
            }
            outPos += hop
            nominalIn += analysisHop
            first = false
        }
        return out.copyOfRange(0, targetLength)
    }
}
