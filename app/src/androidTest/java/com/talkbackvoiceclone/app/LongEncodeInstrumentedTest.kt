// SPDX-License-Identifier: Apache-2.0
package com.talkbackvoiceclone.app

import android.os.Debug
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.talkbackvoiceclone.tts.audio.AudioFileDecoder
import com.talkbackvoiceclone.tts.audio8.Wav
import com.talkbackvoiceclone.tts.model.ModelCatalog
import com.talkbackvoiceclone.tts.moss.MossTtsEngine
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.Locale

/** Memory-focused probe: encodes the full 26 s reference through the chunked path. */
@RunWith(AndroidJUnit4::class)
class LongEncodeInstrumentedTest {
    @Test
    fun encodesChunkedReferenceWithMemoryTrace() {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val ext = ctx.getExternalFilesDir(null)!!
        val decoded = AudioFileDecoder.decodeFile(File(ext, "ref26.wav"), "ref26.wav")
        val rate = decoded.sampleRate
        logMem("decoded")
        val mono16 = File(ext, "ref26_mono.wav")
        Wav.writeMono16(mono16, Wav.floatToPcm16(decoded.samples), rate)
        val engine = MossTtsEngine(ModelCatalog.modelDir(ctx, ModelCatalog.MOSS_ID), threads = 4, highPerformance = false)
        try {
            engine.warmUp()
            logMem("warm")
            val t0 = System.nanoTime()
            val codes = engine.encodeReference(mono16)
            Log.i(TAG, "ENCODED frames=" + codes.size + " ms=" + fmt((System.nanoTime() - t0) / 1e6))
            logMem("encoded")
        } finally {
            engine.close()
        }
        logMem("closed")
    }

    private fun logMem(stage: String) {
        val info = Debug.MemoryInfo()
        Debug.getMemoryInfo(info)
        Log.i(TAG, "MEM stage=" + stage + " pss_mb=" + info.totalPss / 1024 + " private_dirty_mb=" + info.totalPrivateDirty / 1024)
    }

    private fun fmt(v: Double): String = String.format(Locale.US, "%.1f", v)

    private companion object {
        const val TAG = "LONG_ENCODE"
    }
}
