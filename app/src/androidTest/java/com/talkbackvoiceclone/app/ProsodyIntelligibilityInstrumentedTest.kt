// SPDX-License-Identifier: Apache-2.0
package com.talkbackvoiceclone.app

import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.talkbackvoiceclone.tts.ProsodyHint
import com.talkbackvoiceclone.tts.VoiceProfileStore
import com.talkbackvoiceclone.tts.audio8.Wav
import com.talkbackvoiceclone.tts.model.ModelCatalog
import com.talkbackvoiceclone.tts.moss.MossTtsEngine
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.Locale

/** Synthesizes the same sentences at several rates so ASR can compare intelligibility. */
@RunWith(AndroidJUnit4::class)
class ProsodyIntelligibilityInstrumentedTest {
    private val sentences = listOf(
        "Hoy hablamos de inteligencia artificial aplicada a las imágenes dentales.",
        "Cada vez aparecen más estudios que dicen que una inteligencia artificial puede detectar " +
            "enfermedades con una precisión impresionante.",
    )

    @Test
    fun rendersRateVariants() {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val ext = ctx.getExternalFilesDir(null)!!
        val outDir = File(ext, "voice-quality-prosody").apply { mkdirs() }
        val ref = File(VoiceProfileStore.userVoiceDir(ctx), "reference.wav")
        val engine = MossTtsEngine(ModelCatalog.modelDir(ctx, ModelCatalog.MOSS_ID), threads = 4, highPerformance = false)
        try {
            engine.warmUp()
            val codes = engine.encodeReference(ref)
            val variants = listOf(
                "neutral" to ProsodyHint(),
                "rate095" to ProsodyHint(rate = 0.95f, pitch = 1f, volume = 1f),
                "rate090" to ProsodyHint(rate = 0.90f, pitch = 1f, volume = 1f),
                "rate090_lowpitch" to ProsodyHint(rate = 0.90f, pitch = 0.97f, volume = 1f),
            )
            for ((i, text) in sentences.withIndex()) {
                for ((name, hint) in variants) {
                    val pcm = ByteArrayOutputStream()
                    val report = engine.synthesizeStreaming(
                        text,
                        codes,
                        "referencia",
                        null,
                        { chunk -> pcm.write(chunk) },
                        hint,
                    )
                    val file = File(outDir, name + "_s" + (i + 1) + ".wav")
                    Wav.writeMono16(file, pcm.toByteArray(), 48000)
                    Log.i(
                        TAG,
                        "PROSODY variant=" + name + " sentence=" + (i + 1) +
                            " audio_s=" + fmt(report.audioSamples / 48000.0) +
                            " rtf=" + fmt(report.wallMs / 1000.0 / (report.audioSamples / 48000.0)),
                    )
                }
            }
        } finally {
            engine.close()
        }
    }

    private fun fmt(v: Double): String = String.format(Locale.US, "%.1f", v)

    private companion object {
        const val TAG = "PROSODY_ASR"
    }
}
