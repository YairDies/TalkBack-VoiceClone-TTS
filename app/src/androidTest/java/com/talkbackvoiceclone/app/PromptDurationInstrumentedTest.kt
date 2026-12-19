// SPDX-License-Identifier: Apache-2.0
package com.talkbackvoiceclone.app

import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.talkbackvoiceclone.tts.ProsodyPresets
import com.talkbackvoiceclone.tts.VoiceEmotion
import com.talkbackvoiceclone.tts.VoiceProfileStore
import com.talkbackvoiceclone.tts.audio8.Wav
import com.talkbackvoiceclone.tts.model.ModelCatalog
import com.talkbackvoiceclone.tts.moss.MossTtsEngine
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.Locale

/**
 * Compares reference durations (10, 15, 20 and 26 s) on the same three sentences.
 * Outputs go to the app's external files dir under voice-quality-dur/ so the same
 * WavLM-SV + Whisper evaluation can be applied to every variant.
 */
@RunWith(AndroidJUnit4::class)
class PromptDurationInstrumentedTest {
    private val sentences = listOf(
        "Hola, soy Aldo.",
        "Hoy hablamos de inteligencia artificial aplicada a las imágenes dentales.",
        "Cada vez aparecen más estudios que dicen que una inteligencia artificial puede detectar " +
            "enfermedades con una precisión impresionante.",
    )

    @Test
    fun comparesReferenceDurations() {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val ext = ctx.getExternalFilesDir(null)!!
        val outDir = File(ext, "voice-quality-dur").apply { mkdirs() }
        val ref = File(VoiceProfileStore.userVoiceDir(ctx), "reference.wav")
        val (mono, rate) = Wav.monoFloat(ref)
        val engine = MossTtsEngine(ModelCatalog.modelDir(ctx, ModelCatalog.MOSS_ID), threads = 4, highPerformance = false)
        try {
            engine.warmUp()
            for (seconds in listOf(10, 15, 20, 26)) {
                val n = minOf(mono.size, seconds * rate)
                val sliceFile = File(outDir, "ref" + seconds + ".wav")
                Wav.writeMono16(sliceFile, Wav.floatToPcm16(mono.copyOf(n)), rate)
                val t0 = System.nanoTime()
                val codes = engine.encodeReference(sliceFile)
                Log.i(
                    TAG,
                    "DURATION seconds=" + seconds + " samples=" + n + " frames=" + codes.size +
                        " encode_ms=" + fmt((System.nanoTime() - t0) / 1e6),
                )
                for ((i, text) in sentences.withIndex()) {
                    val pcm = ByteArrayOutputStream()
                    val report = engine.synthesizeStreaming(
                        text,
                        codes,
                        "referencia de " + seconds + " segundos",
                        null,
                        { chunk -> pcm.write(chunk) },
                        ProsodyPresets.hint(VoiceEmotion.NEUTRAL),
                    )
                    Wav.writeMono16(File(outDir, "dur" + seconds + "_s" + (i + 1) + ".wav"), pcm.toByteArray(), 48000)
                    Log.i(
                        TAG,
                        "DURATION seconds=" + seconds + " sentence=" + (i + 1) +
                            " first_ms=" + fmt(report.firstAudioMs) +
                            " rtf=" + fmt(report.wallMs / 1000.0 / (report.audioSamples / 48000.0)) +
                            " audio_s=" + fmt(report.audioSamples / 48000.0),
                    )
                }
            }
        } finally {
            engine.close()
        }
    }

    private fun fmt(v: Double): String = String.format(Locale.US, "%.1f", v)

    private companion object {
        const val TAG = "PROMPT_DURATION"
    }
}
