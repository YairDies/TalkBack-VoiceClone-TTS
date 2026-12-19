// SPDX-License-Identifier: Apache-2.0
package com.talkbackvoiceclone.app

import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.talkbackvoiceclone.tts.TtsBackend
import com.talkbackvoiceclone.tts.VoiceProfileRegistrar
import com.talkbackvoiceclone.tts.VoiceProfileStore
import com.talkbackvoiceclone.tts.audio8.Audio8Engine
import com.talkbackvoiceclone.tts.audio8.Wav
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.Locale

/**
 * Device-only check of the encoder and profile store. The reference WAV is pushed with
 * adb (see the "Tests" section of the README) because it is not bundled and is not a
 * user recording.
 */
@RunWith(AndroidJUnit4::class)
class VoiceRegistrationInstrumentedTest {
    @Test
    fun registersReferenceVoiceAndReadsItBack() {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val wav = File(ctx.filesDir, "reference.wav")
        assertTrue("missing " + wav.path, wav.isFile)
        val (audio, rate) = Wav.monoFloat(wav)
        assertEquals(Audio8Engine.SR, rate)
        assertTrue("reference is too short", audio.size > Audio8Engine.SR)

        val transcript = "The quick brown fox jumps over the lazy dog near the riverbank."
        val result = VoiceProfileRegistrar.register(
            ctx,
            audio,
            transcript,
            Locale.US,
            transcript,
        )
        if (result.audio8Encoded) {
            assertTrue(result.frames > 0)
        } else {
            assertEquals(0, result.frames)
        }
        assertTrue(VoiceProfileStore.hasUserVoice(ctx))
        val profile = VoiceProfileStore.load(ctx, VoiceProfileStore.MY_VOICE_ID, TtsBackend.MOSS_TTS_NANO)
        assertNotNull(profile)
        assertEquals(transcript, profile!!.transcript)
        assertEquals(VoiceProfileStore.MY_VOICE_NAME_MOSS, profile.displayName)
        Log.i(
            "VOICE_TEST",
            "registered audio8=" + result.audio8Encoded + " frames=" + result.frames +
                " kept_s=" + result.keptSeconds +
                " create_ms=" + result.createMs +
                " encode_ms=" + result.encodeMs +
                " close_ms=" + result.closeMs,
        )
    }
}
