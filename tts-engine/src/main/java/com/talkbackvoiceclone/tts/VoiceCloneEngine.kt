// SPDX-License-Identifier: Apache-2.0
package com.talkbackvoiceclone.tts

import android.content.Context
import android.os.SystemClock
import android.util.Log
import com.talkbackvoiceclone.tts.audio8.Audio8Engine
import com.talkbackvoiceclone.tts.audio8.PromptConstants
import com.talkbackvoiceclone.tts.audio8.Sampler
import com.talkbackvoiceclone.tts.audio8.Wav
import org.json.JSONObject
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CancellationException
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.min

/**
 * The Audio8-TTS streaming facade used by the Android TTS service.
 *
 * It owns the LiteRT graphs, materializes the model assets once, exposes voice profiles,
 * and turns generated frames into PCM chunks as soon as they are available. The Android
 * service stays responsible only for the TextToSpeechService contract and audio callbacks.
 */
class VoiceCloneEngine(context: Context) : AutoCloseable {

    data class LoadReport(
        val loadMs: Double,
        val policy: BackendPolicy,
        val codecBackend: String,
        val codecMode: String,
        val kvCache: Int,
        val weightCache: Map<String, Any?>,
        val gpuCheck: Map<String, Any>?,
        val gpuError: String?,
        val modelDir: String,
    )

    data class SynthesisReport(
        val textChunks: Int,
        val frames: Int,
        val audioSamples: Int,
        val audioSeconds: Double,
        val firstAudioMs: Double,
        val wallMs: Double,
        val computeMs: Double,
        val callbackMs: Double,
        val codecMs: Double,
        val codecBackend: String,
        val stoppedBy: String,
    )

    private val appContext = context.applicationContext
    private val synthesisLock = Any()
    private val policy = BackendPolicy.detect()

    @Volatile
    private var audio8: Audio8Engine? = null

    @Volatile
    private var report: LoadReport? = null

    @Volatile
    private var closed = false

    @Volatile
    private var currentCancel: AtomicBoolean? = null

    val backendPolicy: BackendPolicy get() = policy
    val isLoaded: Boolean get() = audio8 != null

    /** Copies the model assets and creates all LiteRT graphs. Safe to call more than once. */
    @Synchronized
    fun load(onProgress: ((String, Int, Int) -> Unit)? = null): LoadReport {
        check(!closed) { "VoiceCloneEngine is closed" }
        report?.let { return it }
        val t0 = SystemClock.elapsedRealtimeNanos()
        Log.i(TAG, "LOAD start " + policy.summary)
        val modelDir = ModelStore.ensureModels(appContext, onProgress = onProgress)
        val constantsJson = appContext.assets.open("audio8/prompt_constants.json").use {
            it.bufferedReader().readText()
        }
        val constants = PromptConstants(constantsJson)
        val checkReference = runCatching { readCheckReference() }
            .onFailure { Log.e(TAG, "GPU codec check reference unavailable; codec will use CPU", it) }
            .getOrNull()
        val codecMode = if (policy.codecMode == "auto" && checkReference == null) "cpu" else policy.codecMode
        val gpuCache = File(File(appContext.cacheDir, "audio8"), "gpu").apply { mkdirs() }
        val weightCache = ModelStore.cacheDir(appContext)
        val engine = Audio8Engine(
            dir = modelDir,
            gpuCacheDir = gpuCache,
            constants = constants,
            threads = policy.threads,
            weightCacheDir = weightCache,
            codecMode = codecMode,
            checkReference = checkReference,
            // The 192-frame decoder is only needed for speech longer than 5.9 s. Creating it
            // lazily saves one graph (~262 MB) and ~10 s of cold load on memory-tight phones.
            t192AtLoad = false,
        )
        audio8 = engine
        val loadMs = (SystemClock.elapsedRealtimeNanos() - t0) / 1e6
        val r = LoadReport(
            loadMs = loadMs,
            policy = policy,
            codecBackend = engine.codecBackend,
            codecMode = codecMode,
            kvCache = engine.cache,
            weightCache = engine.weightCacheStats,
            gpuCheck = engine.gpuCheck,
            gpuError = engine.gpuError,
            modelDir = modelDir.path,
        )
        report = r
        Log.i(TAG, "LOAD done ms=" + String.format(java.util.Locale.US, "%.1f", loadMs) +
            " codec=" + engine.codecBackend + " kv=" + engine.cache +
            " create_ms=" + engine.createMs + " warmup_ms=" + engine.warmupMs)
        Log.i("BACKEND", policy.summary + " codec_result=" + engine.codecBackend)
        engine.gpuCheck?.let { Log.i(TAG, "GPU_CODEC_CHECK " + it) }
        engine.gpuError?.let { Log.w(TAG, "GPU codec fallback: " + it) }
        return r
    }

    /**
     * Synthesizes [text] with [voiceProfile] and emits mono 16-bit PCM chunks as they are decoded.
     *
     * The method is synchronous and serialized: the TextToSpeechService thread calls it, and the
     * callback must drain or enqueue each chunk before returning. A second call is not allowed
     * until the first returns. Chunks are sentence/phrase sized; within a sentence the first
     * decoder call happens after 16 frames (about 0.74 s of audio), then every 64 frames.
     */
    fun synthesizeStreaming(
        text: String,
        voiceProfile: VoiceProfile,
        callback: (ByteArray) -> Unit,
    ): SynthesisReport = synthesizeStreaming(text, voiceProfile, null, callback)

    fun synthesizeStreaming(
        text: String,
        voiceProfile: VoiceProfile,
        cancel: AtomicBoolean?,
        callback: (ByteArray) -> Unit,
    ): SynthesisReport {
        check(!closed) { "VoiceCloneEngine is closed" }
        val engine = audio8 ?: error("VoiceCloneEngine.load() has not completed")
        val token = cancel ?: AtomicBoolean(false)
        currentCancel = token
        try {
            synchronized(synthesisLock) {
                if (token.get()) throw CancellationException("cancelled before synthesis")
                val clean = Audio8Engine.clean(text)
                require(clean.isNotEmpty()) { "empty text" }
                val audio8Codes = voiceProfile.codes
                    ?: error("Voice profile has no Audio8 codes; download Audio8-TTS and re-record this voice")
                val chunks = StreamingTextChunker.split(clean, { engine.tokenizer.encode(it).size })
                require(chunks.isNotEmpty()) { "the text chunker produced no chunks" }

                val t0 = SystemClock.elapsedRealtimeNanos()
                var firstAudioNs = 0L
                var audioSamples = 0
                var frames = 0
                var callbackNs = 0L
                var codecMs = 0.0
                var codecBackend = "none"
                var stoppedBy = "eos"

                for ((index, chunk) in chunks.withIndex()) {
                    if (token.get()) throw CancellationException("cancelled before chunk " + index)
                    val sampler = Sampler(false, DEFAULT_SEED + index)
                    val r = engine.generateStreaming(
                        text = chunk,
                        refText = voiceProfile.transcript,
                        refCodes = audio8Codes,
                        sampler = sampler,
                        cancel = token,
                        maxNew = Audio8Engine.MAX_NEW,
                        firstChunkFrames = FIRST_CHUNK_FRAMES,
                        nextChunkFrames = NEXT_CHUNK_FRAMES,
                    ) { samples ->
                        if (samples.isEmpty()) return@generateStreaming
                        val pcm = Wav.floatToPcm16(samples)
                        if (firstAudioNs == 0L) firstAudioNs = SystemClock.elapsedRealtimeNanos()
                        val c0 = SystemClock.elapsedRealtimeNanos()
                        callback(pcm)
                        callbackNs += SystemClock.elapsedRealtimeNanos() - c0
                        audioSamples += samples.size
                    }
                    frames += r.frames
                    codecMs += (r.stats["codec_ms"] as? Double) ?: 0.0
                    if (r.codecInfo["codec_backend"] is String) codecBackend = r.codecInfo["codec_backend"] as String
                    if (r.stoppedBy == "limit") stoppedBy = "limit"
                    if (r.frames == 0) Log.w(TAG, "chunk " + index + " produced no frames")
                }
                if (audioSamples == 0) error("the model produced no audio")
                val tEnd = SystemClock.elapsedRealtimeNanos()
                val wallMs = (tEnd - t0) / 1e6
                val callbackMs = callbackNs / 1e6
                val firstAudioMs = if (firstAudioNs == 0L) Double.NaN else (firstAudioNs - t0) / 1e6
                val result = SynthesisReport(
                    textChunks = chunks.size,
                    frames = frames,
                    audioSamples = audioSamples,
                    audioSeconds = audioSamples / Audio8Engine.SR.toDouble(),
                    firstAudioMs = firstAudioMs,
                    wallMs = wallMs,
                    computeMs = wallMs - callbackMs,
                    callbackMs = callbackMs,
                    codecMs = codecMs,
                    codecBackend = codecBackend,
                    stoppedBy = stoppedBy,
                )
                Log.i(TAG, "SYNTH chunks=" + chunks.size + " frames=" + frames +
                    " audio_s=" + String.format(java.util.Locale.US, "%.3f", result.audioSeconds) +
                    " first_audio_ms=" + String.format(java.util.Locale.US, "%.1f", firstAudioMs) +
                    " wall_ms=" + String.format(java.util.Locale.US, "%.1f", wallMs) +
                    " compute_ms=" + String.format(java.util.Locale.US, "%.1f", result.computeMs) +
                    " codec_ms=" + String.format(java.util.Locale.US, "%.1f", result.codecMs) +
                    " codec=" + codecBackend + " stop=" + stoppedBy)
                return result
            }
        } finally {
            if (currentCancel === token) currentCancel = null
        }
    }

    /** Requests cancellation of the active synthesis; safe to call from the TTS binder thread. */
    fun cancel() {
        currentCancel?.set(true)
    }

    @Synchronized
    override fun close() {
        if (closed) return
        closed = true
        audio8?.close()
        audio8 = null
        report = null
    }

    private fun readCheckReference(): Audio8Engine.CheckReference {
        val assets = appContext.assets
        val o = JSONObject(assets.open("audio8/codec_check_T128.json").use { it.bufferedReader().readText() })
        val rows = o.getJSONArray("codes")
        require(rows.length() == Audio8Engine.NUM_CB) { "codec check has " + rows.length() + " code rows" }
        val codes = Array(Audio8Engine.NUM_CB) { q ->
            rows.getJSONArray(q).let { r -> IntArray(r.length()) { r.getInt(it) } }
        }
        val bytes = assets.open("audio8/" + o.getString("wav_file")).use { it.readBytes() }
        val wav = FloatArray(bytes.size / 4)
        ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer().get(wav)
        val n = min(codes[0].size, 128)
        require(n > 0 && wav.size == n * Audio8Engine.FRAME) {
            "codec check has " + wav.size + " samples for " + n + " frames"
        }
        return Audio8Engine.CheckReference(codes, wav, o.optString("voice", "bundled") + " CPU reference")
    }

    private companion object {
        const val TAG = "VoiceCloneEngine"
        const val DEFAULT_SEED = 42L
        const val FIRST_CHUNK_FRAMES = 16
        // Decode infrequently after the first chunk: every decoder call has a fixed cost,
        // and on slower phones a 64-frame cadence triples that cost for short sentences.
        const val NEXT_CHUNK_FRAMES = 128
    }
}
