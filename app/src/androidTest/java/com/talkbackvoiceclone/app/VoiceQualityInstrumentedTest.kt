// SPDX-License-Identifier: Apache-2.0
package com.talkbackvoiceclone.app

import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.talkbackvoiceclone.tts.ProsodyPresets
import com.talkbackvoiceclone.tts.VoiceEmotion
import com.talkbackvoiceclone.tts.VoiceProfileRegistrar
import com.talkbackvoiceclone.tts.VoiceProfileStore
import com.talkbackvoiceclone.tts.audio.AudioFileDecoder
import com.talkbackvoiceclone.tts.audio8.Wav
import com.talkbackvoiceclone.tts.model.ModelCatalog
import com.talkbackvoiceclone.tts.moss.MossTtsEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.Locale

/**
 * Registers the 26 s Spanish reference (pushed to the app's external files dir as
 * ref26.wav), encodes it with the MOSS codec, and writes the six clips used by the
 * voice-quality protocol plus one styled clip into voice-quality/.
 *
 * adb push "audio_clonacion_stereo duplicado.wav" /sdcard/Android/data/com.talkbackvoiceclone.app/files/ref26.wav
 */
@RunWith(AndroidJUnit4::class)
class VoiceQualityInstrumentedTest {
    private val transcript =
        "Hola soy Aldo y bienvenidos a un nuevo episodio de Después del Paper. " +
            "Cada vez aparecen más estudios diciendo que una inteligencia artificial puede detectar " +
            "enfermedades con una precisión que es impresionante. " +
            "Pero ¿cómo sabemos cuál era la respuesta correcta con la que se comparó a esa inteligencia artificial? " +
            "Hoy vamos a hablar justamente de eso con Ricardo Eugenio González Valenzuela, investigador que " +
            "estudia inteligencia artificial aplicada a imágenes dentales."

    private val sentences = listOf(
        "Hola, soy Aldo.",
        "Hoy hablamos de inteligencia artificial aplicada a las imágenes dentales.",
        "Cada vez aparecen más estudios que dicen que una inteligencia artificial puede detectar " +
            "enfermedades con una precisión impresionante.",
    )

    @Test
    fun longReferenceBuildsQualityClips() {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        assertTrue("MOSS model missing", ModelCatalog.isDownloaded(ctx, ModelCatalog.MOSS_ID))
        val ext = ctx.getExternalFilesDir(null)!!
        val src = File(ext, "ref26.wav")
        assertTrue("missing " + src.path, src.isFile)

        val decoded = AudioFileDecoder.decodeFile(src, "ref26.wav")
        Log.i(TAG, "REF decode samples=" + decoded.samples.size + " rate=" + decoded.sampleRate +
            " seconds=" + decoded.durationSeconds + " container=" + decoded.container)
        assertTrue("reference must be 10-30 s", decoded.durationSeconds in 10.0..30.0)

        val result = VoiceProfileRegistrar.register(
            ctx,
            decoded.samples,
            transcript,
            Locale.forLanguageTag("es-CO"),
            "",
            decoded.sampleRate,
        )
        Log.i(TAG, "REF registered kept_s=" + result.keptSeconds + " audio8=" + result.audio8Encoded +
            " frames=" + result.frames)
        val profile = VoiceProfileStore.load(
            ctx,
            VoiceProfileStore.MY_VOICE_ID,
            com.talkbackvoiceclone.tts.TtsBackend.MOSS_TTS_NANO,
        )
        assertNotNull(profile)
        assertEquals(transcript, profile!!.transcript)

        val outDir = File(ext, "voice-quality").apply { mkdirs() }
        // Keep a 16-bit mono copy of the reference for the PC-side embedding tool.
        val (refMono, refRate) = Wav.monoFloat(File(VoiceProfileStore.userVoiceDir(ctx), "reference.wav"))
        Wav.writeMono16(File(outDir, "reference_mono.wav"), Wav.floatToPcm16(refMono), refRate)

        val engine = MossTtsEngine(
            ModelCatalog.modelDir(ctx, ModelCatalog.MOSS_ID),
            threads = 4,
            highPerformance = false,
        )
        try {
            engine.warmUp()
            val t0 = System.nanoTime()
            val codes = engine.encodeReference(File(VoiceProfileStore.userVoiceDir(ctx), "reference.wav"))
            Log.i(TAG, "REF encoded frames=" + codes.size + " ms=" + ((System.nanoTime() - t0) / 1e6))

            // Blank ref_text must be rejected before any synthesis.
            var rejected = false
            try {
                engine.synthesizeStreaming("Hola.", codes, "  ", null, callback = { })
            } catch (e: MossTtsEngine.MissingReferenceTextException) {
                rejected = true
            }
            assertTrue("blank ref_text must be rejected", rejected)

            for ((i, text) in sentences.withIndex()) {
                val clonedPcm = ByteArrayOutputStream()
                val reportCloned = engine.synthesizeStreaming(
                    text,
                    codes,
                    transcript,
                    null,
                    { pcm -> clonedPcm.write(pcm) },
                    ProsodyPresets.hint(VoiceEmotion.NEUTRAL),
                )
                Wav.writeMono16(File(outDir, "cloned_" + (i + 1) + ".wav"), clonedPcm.toByteArray(), 48000)

                val basePcm = ByteArrayOutputStream()
                val reportBase = engine.synthesizeStreaming(
                    text,
                    null,
                    null,
                    null,
                    { pcm -> basePcm.write(pcm) },
                    ProsodyPresets.hint(VoiceEmotion.NEUTRAL),
                )
                Wav.writeMono16(File(outDir, "base_" + (i + 1) + ".wav"), basePcm.toByteArray(), 48000)

                Log.i(
                    TAG,
                    "QUALITY sentence=" + (i + 1) + " chars=" + text.length +
                        " cloned_frames=" + reportCloned.frames +
                        " cloned_first_ms=" + fmt(reportCloned.firstAudioMs) +
                        " cloned_wall_ms=" + fmt(reportCloned.wallMs) +
                        " cloned_rtf=" + fmt(rtf(reportCloned)) +
                        " cloned_audio_s=" + fmt(reportCloned.audioSamples / 48000.0) +
                        " base_frames=" + reportBase.frames +
                        " base_first_ms=" + fmt(reportBase.firstAudioMs) +
                        " base_rtf=" + fmt(rtf(reportBase)) +
                        " base_audio_s=" + fmt(reportBase.audioSamples / 48000.0),
                )
            }

            // Styled clip for the prosody table.
            val styledPcm = ByteArrayOutputStream()
            val reportStyled = engine.synthesizeStreaming(
                sentences[1],
                codes,
                transcript,
                null,
                { pcm -> styledPcm.write(pcm) },
                ProsodyPresets.hint(VoiceEmotion.WARM),
            )
            Wav.writeMono16(File(outDir, "cloned_2_warm.wav"), styledPcm.toByteArray(), 48000)
            Log.i(
                TAG,
                "QUALITY styled emotion=warm audio_s=" + fmt(reportStyled.audioSamples / 48000.0) +
                    " rtf=" + fmt(rtf(reportStyled)),
            )
        } finally {
            engine.close()
        }
    }

    private fun rtf(report: MossTtsEngine.SynthesisReport): Double =
        report.wallMs / 1000.0 / (report.audioSamples / 48000.0)

    private fun fmt(v: Double): String = String.format(Locale.US, "%.1f", v)

    private companion object {
        const val TAG = "VOICE_QUALITY"
    }
}
