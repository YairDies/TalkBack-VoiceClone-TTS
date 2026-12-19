// SPDX-License-Identifier: Apache-2.0
package com.talkbackvoiceclone.app

import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.talkbackvoiceclone.tts.VoiceProfileStore
import com.talkbackvoiceclone.tts.model.ModelCatalog
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * End-to-end check of the TTS service with the downloaded MOSS-TTS-Nano INT8 model.
 * Run after downloading the model on the device:
 *   adb shell am instrument -w -r -e class com.talkbackvoiceclone.app.MossTtsInstrumentedTest \
 *     com.talkbackvoiceclone.app.test/androidx.test.runner.AndroidJUnitRunner
 */
@RunWith(AndroidJUnit4::class)
class MossTtsInstrumentedTest {
    @Test
    fun serviceSynthesizesWithClonedVoice() {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        assertTrue("Download MOSS in Model Manager first", ModelCatalog.isDownloaded(ctx, ModelCatalog.MOSS_ID))
        Log.i(TAG, "user_voice_present=" + VoiceProfileStore.hasUserVoice(ctx))

        val done = CountDownLatch(2)
        val error = AtomicInteger(0)
        val init = CountDownLatch(1)
        var tts: TextToSpeech? = null
        tts = TextToSpeech(ctx, { status ->
            Log.i(TAG, "init status=" + status)
            if (status == TextToSpeech.SUCCESS) {
                val t = tts
                if (t != null) {
                    val lang = t.setLanguage(Locale.US)
                    Log.i(TAG, "setLanguage=" + lang + " voices=" + t.voices?.size)
                    t.voices?.firstOrNull { it.name.contains("MOSS") || it.name.contains("Clonada") }?.let { v ->
                        val vr = t.setVoice(v)
                        Log.i(TAG, "setVoice " + v.name + " -> " + vr)
                    }
                    t.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                        override fun onStart(utteranceId: String?) {
                            Log.i(TAG, "utterance onStart " + utteranceId)
                        }

                        override fun onDone(utteranceId: String?) {
                            Log.i(TAG, "utterance onDone " + utteranceId)
                            done.countDown()
                        }

                        @Deprecated("Deprecated in Java")
                        override fun onError(utteranceId: String?) {
                            error.set(TextToSpeech.ERROR)
                            Log.e(TAG, "utterance onError " + utteranceId)
                            done.countDown()
                        }

                        override fun onError(utteranceId: String?, errorCode: Int) {
                            error.set(errorCode)
                            Log.e(TAG, "utterance onError " + utteranceId + " code=" + errorCode)
                            done.countDown()
                        }
                    })
                    val r1 = t.speak(
                        "This is a test of the cloned voice engine.",
                        TextToSpeech.QUEUE_FLUSH,
                        null,
                        "moss-service-test-1",
                    )
                    val r2 = t.speak(
                        "The second sentence measures the warm real time factor.",
                        TextToSpeech.QUEUE_ADD,
                        null,
                        "moss-service-test-2",
                    )
                    Log.i(TAG, "speak results=" + r1 + "," + r2)
                    if (r1 == TextToSpeech.ERROR) done.countDown()
                    if (r2 == TextToSpeech.ERROR) done.countDown()
                }
            }
            init.countDown()
        }, ctx.packageName)
        assertTrue("TTS init timed out", init.await(30, TimeUnit.SECONDS))
        assertTrue("Synthesis timed out", done.await(240, TimeUnit.SECONDS))
        Log.i(TAG, "errorCode=" + error.get())
        try {
            tts?.shutdown()
        } catch (_: Throwable) {
        }
        assertTrue("TTS reported error code " + error.get(), error.get() == 0)
    }

    private companion object {
        const val TAG = "MOSS_TEST"
    }
}
