// SPDX-License-Identifier: Apache-2.0
package com.talkbackvoiceclone.app

import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.talkbackvoiceclone.tts.TtsBackend
import com.talkbackvoiceclone.tts.VoiceProfileRegistrar
import com.talkbackvoiceclone.tts.VoiceProfileStore
import com.talkbackvoiceclone.tts.audio.AudioFileDecoder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.Locale

/**
 * Device check of reference validation and profile storage. The reference WAV is pushed
 * with adb because it is a real voice and is not committed:
 *
 * adb push "audio_clonacion_stereo duplicado.wav" \
 *   /sdcard/Android/data/com.talkbackvoiceclone.app/files/ref26.wav
 */
@RunWith(AndroidJUnit4::class)
class VoiceRegistrationInstrumentedTest {
    private val transcript =
        "Hola soy Aldo y bienvenidos a un nuevo episodio de Después del Paper. " +
            "Cada vez aparecen más estudios diciendo que una inteligencia artificial puede detectar " +
            "enfermedades con una precisión que es impresionante."

    @Test
    fun registersLongReferenceAndRejectsShortOne() {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val src = File(ctx.getExternalFilesDir(null)!!, "ref26.wav")
        assumeTrue("push ref26.wav first", src.isFile)
        val decoded = AudioFileDecoder.decodeFile(src, "ref26.wav")
        assertTrue(decoded.durationSeconds in 10.0..30.0)

        val result = VoiceProfileRegistrar.register(
            ctx,
            decoded.samples,
            transcript,
            Locale.forLanguageTag("es-CO"),
            "",
            decoded.sampleRate,
        )
        Log.i(
            "VOICE_TEST",
            "registered audio8=" + result.audio8Encoded + " frames=" + result.frames +
                " kept_s=" + result.keptSeconds + " encode_ms=" + result.encodeMs,
        )
        if (result.audio8Encoded) assertTrue(result.frames > 0) else assertEquals(0, result.frames)
        assertTrue(VoiceProfileStore.hasUserVoice(ctx))
        val profile = VoiceProfileStore.load(ctx, VoiceProfileStore.MY_VOICE_ID, TtsBackend.MOSS_TTS_NANO)
        assertNotNull(profile)
        assertEquals(transcript, profile!!.transcript)
        assertEquals(VoiceProfileStore.MY_VOICE_NAME_MOSS, profile.displayName)

        // A 5 s reference must be rejected before anything is written.
        val short = decoded.samples.copyOf(5 * decoded.sampleRate)
        var rejected = false
        try {
            VoiceProfileRegistrar.register(ctx, short, transcript, Locale.US, "", decoded.sampleRate)
        } catch (e: IllegalArgumentException) {
            rejected = true
            assertTrue(e.message!!.contains("demasiado corta"))
        }
        assertTrue("5 s reference must be rejected", rejected)

        // Blank ref_text must be rejected too.
        var blankRejected = false
        try {
            VoiceProfileRegistrar.register(ctx, decoded.samples, "   ", Locale.US, "", decoded.sampleRate)
        } catch (e: IllegalArgumentException) {
            blankRejected = true
            assertTrue(e.message!!.contains("ref_text"))
        }
        assertTrue("blank ref_text must be rejected", blankRejected)
    }
}
