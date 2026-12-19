// SPDX-License-Identifier: Apache-2.0
package com.talkbackvoiceclone.tts

import android.media.AudioFormat
import android.os.Debug
import android.os.SystemClock
import android.speech.tts.SynthesisCallback
import android.speech.tts.SynthesisRequest
import android.speech.tts.TextToSpeech
import android.speech.tts.TextToSpeechService
import android.speech.tts.Voice
import android.util.Log
import com.talkbackvoiceclone.tts.audio8.Audio8Engine
import com.talkbackvoiceclone.tts.model.ModelCatalog
import com.talkbackvoiceclone.tts.moss.MossTtsEngine
import java.io.File
import java.util.Locale
import java.util.concurrent.Callable
import java.util.concurrent.CancellationException
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Android TTS engine that selects and runs an on-device voice-cloning backend.
 *
 * - On Snapdragon 870-class hardware the default is MOSS-TTS-Nano INT8 (ONNX Runtime).
 * - On Snapdragon 8 Gen 3/4/5 hardware Audio8-TTS is preferred when downloaded.
 * - Model files are downloaded on demand by ModelManagerActivity; the APK contains no
 *   weights.
 *
 * onSynthesizeText() calls callback.start() immediately, waits for the one-time engine
 * load if needed, then forwards PCM chunks as the backend produces them. The service runs
 * in the :tts process to keep inference memory away from the UI process.
 */
class VoiceCloneTtsService : TextToSpeechService() {

    private class ModelNotDownloadedException(val backend: TtsBackend) : IllegalStateException(
        backend.displayName + " model is not downloaded. Open Model Manager and download it first.",
    )

    private val initExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "VoiceCloneTts-init").apply { isDaemon = true }
    }
    private val loadLock = Any()

    @Volatile private var backend: TtsBackend = TtsBackend.MOSS_TTS_NANO
    @Volatile private var policy: BackendPolicy? = null
    @Volatile private var audio8: VoiceCloneEngine? = null
    @Volatile private var moss: MossTtsEngine? = null
    @Volatile private var loadFuture: Future<Unit>? = null
    @Volatile private var loadMs = 0.0
    @Volatile private var activeVoice: VoiceProfile? = null
    @Volatile private var currentLanguage: Array<String>? = null
    @Volatile private var currentCancel: AtomicBoolean? = null
    @Volatile private var stopped = false

    override fun onCreate() {
        super.onCreate()
        val resolved = BackendPolicy.resolve(applicationContext)
        policy = resolved
        backend = resolved.selectedBackend
        // Load in the background if the selected model is already on disk. If it is not,
        // the first synthesis reports ERROR_NOT_INSTALLED_YET (or loads it after download).
        if (isModelDownloaded(backend)) {
            synchronized(loadLock) { startLoadLocked() }
        } else {
            Log.i(TAG, "selected backend " + backend.displayName + " but its model is not downloaded yet")
        }
    }

    override fun onDestroy() {
        currentCancel?.set(true)
        runCatching { audio8?.close() }
        runCatching { moss?.close() }
        audio8 = null
        moss = null
        initExecutor.shutdownNow()
        super.onDestroy()
    }

    override fun onGetLanguage(): Array<String>? = currentLanguage?.copyOf()

    override fun onIsLanguageAvailable(lang: String?, country: String?, variant: String?): Int =
        LanguageSupport.availability(lang, country, variant)

    @Synchronized
    override fun onLoadLanguage(lang: String?, country: String?, variant: String?): Int {
        val availability = LanguageSupport.availability(lang, country, variant)
        currentLanguage = if (availability == TextToSpeech.LANG_NOT_SUPPORTED) {
            null
        } else {
            arrayOf(lang.orEmpty(), country.orEmpty(), variant.orEmpty())
        }
        return availability
    }

    override fun onGetVoices(): List<Voice> {
        return runCatching {
            VoiceProfileStore.available(this, backend).map { profile ->
                Voice(
                    profile.displayName,
                    profile.locale,
                    Voice.QUALITY_HIGH,
                    Voice.LATENCY_NORMAL,
                    false,
                    emptySet(),
                )
            }
        }.onFailure { Log.e(TAG, "Could not read voice profiles", it) }.getOrDefault(emptyList())
    }

    override fun onIsValidVoiceName(voiceName: String?): Int =
        if (VoiceProfileStore.resolve(this, voiceName, backend) != null) TextToSpeech.SUCCESS else TextToSpeech.ERROR

    override fun onLoadVoice(voiceName: String?): Int {
        val profile = VoiceProfileStore.resolve(this, voiceName, backend)
        return if (profile == null) {
            Log.w(TAG, "onLoadVoice rejected: " + voiceName + " backend=" + backend.name)
            TextToSpeech.ERROR
        } else {
            activeVoice = profile
            Log.i(TAG, "onLoadVoice id=" + profile.id + " name=" + profile.displayName + " backend=" + backend.name)
            TextToSpeech.SUCCESS
        }
    }

    override fun onGetDefaultVoiceNameFor(lang: String?, country: String?, variant: String?): String? {
        if (!LanguageSupport.isSupported(lang)) return null
        val profiles = VoiceProfileStore.available(this, backend)
        if (profiles.isEmpty()) return null
        val user = profiles.firstOrNull { !it.bundled }
        if (user != null) return user.displayName
        if (backend == TtsBackend.MOSS_TTS_NANO) return VoiceProfileStore.MOSS_BUILTIN_NAME
        val requested = LanguageSupport.localeFor(lang, country)
        return (profiles.firstOrNull { it.locale.language == requested.language } ?: profiles.first()).displayName
    }

    override fun onSynthesizeText(request: SynthesisRequest, callback: SynthesisCallback) {
        val text = request.charSequenceText?.toString().orEmpty()
        if (text.isBlank()) {
            callback.error(TextToSpeech.ERROR_INVALID_REQUEST)
            return
        }
        refreshBackendIfIdle()
        stopped = false
        val cancel = AtomicBoolean(false)
        currentCancel = cancel
        val sampleRate = if (backend == TtsBackend.MOSS_TTS_NANO) MOSS_SAMPLE_RATE else Audio8Engine.SR
        callback.start(sampleRate, AudioFormat.ENCODING_PCM_16BIT, 1)
        val startNs = SystemClock.elapsedRealtimeNanos()

        var firstAudioNs = 0L
        var audioBytes = 0
        var firstLogged = false

        val selectedBackend = backend
        val requested = if (request.voiceName.isNullOrBlank()) {
            activeVoice
        } else {
            VoiceProfileStore.resolve(this, request.voiceName, selectedBackend) ?: activeVoice
        }
        val profile = requested ?: VoiceProfileStore.defaultProfile(this, selectedBackend)
        if (profile == null) {
            Log.e(TAG, "No voice profile installed for " + selectedBackend.name)
            callback.error(TextToSpeech.ERROR_NOT_INSTALLED_YET)
            return
        }

        // Returns the number of PCM bytes handed to SynthesisCallback so far.
        fun emitPcm(pcm: ByteArray) {
            if (firstAudioNs == 0L) firstAudioNs = SystemClock.elapsedRealtimeNanos()
            audioBytes += pcm.size
            var offset = 0
            while (offset < pcm.size) {
                val n = minOf(callback.maxBufferSize, pcm.size - offset)
                check(n > 0) { "SynthesisCallback.maxBufferSize returned " + n }
                callback.audioAvailable(pcm, offset, n)
                offset += n
            }
            if (!firstLogged) {
                firstLogged = true
                Log.i(
                    "TTFA",
                    "backend=" + selectedBackend.name +
                        " first_audio_ms=" + fmt((firstAudioNs - startNs) / 1e6) +
                        " load_ms=" + fmt(loadMs) +
                        " voice=" + profile.id +
                        " text_chars=" + text.length,
                )
            }
        }

        try {
            awaitLoaded()
            if (cancel.get() || stopped) throw CancellationException("stopped before synthesis")
            val synthStartNs = SystemClock.elapsedRealtimeNanos()
            val prosody = ProsodyPreferences(this).load()
            var computeMs = Double.NaN

            when (selectedBackend) {
                TtsBackend.MOSS_TTS_NANO -> {
                    val engine = moss ?: throw IllegalStateException("MOSS engine is not loaded")
                    val prompt = resolveMossPrompt(profile, engine)
                    val report = engine.synthesizeStreaming(
                        text = text,
                        promptCodes = prompt,
                        refText = profile.transcript,
                        cancel = cancel,
                        callback = { pcm -> emitPcm(pcm) },
                        prosody = prosody,
                    )
                    computeMs = report.computeMs
                }
                TtsBackend.AUDIO8_TTS -> {
                    val engine = audio8 ?: throw IllegalStateException("Audio8 engine is not loaded")
                    val report = engine.synthesizeStreaming(text, profile, cancel) { pcm -> emitPcm(pcm) }
                    computeMs = report.computeMs
                }
            }
            if (cancel.get() || stopped) throw CancellationException("stopped during synthesis")
            callback.done()

            val synthMs = (SystemClock.elapsedRealtimeNanos() - synthStartNs) / 1e6
            val audioSeconds = audioBytes / 2.0 / sampleRate
            val rtf = if (audioSeconds > 0.0) (synthMs / 1000.0) / audioSeconds else Double.NaN
            val rtfCompute = if (audioSeconds > 0.0 && !computeMs.isNaN()) (computeMs / 1000.0) / audioSeconds else Double.NaN
            Log.i(
                "RTF",
                "backend=" + selectedBackend.name +
                    " rtf=" + fmt(rtf) +
                    " rtf_compute=" + fmt(rtfCompute) +
                    " compute_ms=" + fmt(computeMs) +
                    " synth_ms=" + fmt(synthMs) +
                    " audio_s=" + fmt(audioSeconds) +
                    " voice=" + profile.id +
                    " sample_rate=" + sampleRate +
                    " text_chars=" + text.length,
            )
            logMemory("after_synthesis_" + selectedBackend.name)
            Log.i(
                TAG,
                "SYNTH backend=" + selectedBackend.name +
                    " voice=" + profile.id +
                    " audio_chunks_bytes=" + audioBytes +
                    " stopped_by=" + if (firstAudioNs == 0L) "no_audio" else "done" +
                    " first_audio_ms=" + fmt(if (firstAudioNs == 0L) Double.NaN else (firstAudioNs - startNs) / 1e6) +
                    " synth_ms=" + fmt(synthMs),
            )
        } catch (c: CancellationException) {
            Log.i(TAG, "SYNTH cancelled: " + c.message)
            runCatching { callback.error(TextToSpeech.ERROR_SYNTHESIS) }
        } catch (t: Throwable) {
            Log.e(TAG, "SYNTH failed backend=" + selectedBackend.name, t)
            val code = when (t) {
                is ModelNotDownloadedException, is ModelStore.MissingModelAssets,
                is MossTtsEngine.MissingModelException -> TextToSpeech.ERROR_NOT_INSTALLED_YET
                is MossTtsEngine.MissingReferenceTextException -> TextToSpeech.ERROR_INVALID_REQUEST
                else -> TextToSpeech.ERROR_SYNTHESIS
            }
            runCatching { callback.error(code) }
        } finally {
            if (currentCancel === cancel) currentCancel = null
        }
    }

    override fun onStop() {
        stopped = true
        currentCancel?.set(true)
        runCatching { audio8?.cancel() }
    }

    private fun refreshBackendIfIdle() {
        if (isReady()) return
        val resolved = BackendPolicy.resolve(applicationContext)
        synchronized(loadLock) {
            if (isReady()) return
            val running = loadFuture?.let { !it.isDone } == true
            if (!running && resolved.selectedBackend != backend) {
                Log.i(TAG, "backend changed while idle: " + backend.name + " -> " + resolved.selectedBackend.name)
                backend = resolved.selectedBackend
                policy = resolved
            } else if (policy == null) {
                policy = resolved
                backend = resolved.selectedBackend
            }
        }
    }

    private fun isModelDownloaded(selected: TtsBackend): Boolean =
        ModelCatalog.isDownloaded(this, selected.modelId)

    private fun isReady(): Boolean = audio8 != null || moss != null

    private fun startLoadLocked(): Future<Unit> {
        loadFuture?.let { existing ->
            if (!existing.isDone) return existing
        }
        val selected = backend
        val resolvedPolicy = policy ?: BackendPolicy.resolve(applicationContext)
        val future = initExecutor.submit(Callable {
            val started = SystemClock.elapsedRealtimeNanos()
            when (selected) {
                TtsBackend.MOSS_TTS_NANO -> {
                    val dir = ModelCatalog.modelDir(applicationContext, ModelCatalog.MOSS_ID)
                    if (!ModelCatalog.isDownloaded(applicationContext, ModelCatalog.MOSS_ID)) {
                        throw ModelNotDownloadedException(selected)
                    }
                    val engine = MossTtsEngine(
                        dir,
                        threads = resolvedPolicy.mossThreads,
                        highPerformance = PerformanceMode.isEnabled(applicationContext),
                    )
                    runCatching { engine.warmUp() }.onFailure { Log.w(TAG, "MOSS warmup failed (continuing)", it) }
                    moss = engine
                    loadMs = (SystemClock.elapsedRealtimeNanos() - started) / 1e6
                    Log.i(
                        TAG,
                        "LOAD done backend=MOSS ms=" + fmt(loadMs) + " threads=" + resolvedPolicy.mossThreads +
                            " high_performance=" + PerformanceMode.isEnabled(applicationContext),
                    )
                    logMemory("moss_loaded")
                    // Pre-encode the user's reference once so the first synthesis is warm.
                    val ref = VoiceProfileStore.userReferenceFile(applicationContext)
                    if (ref != null) {
                        runCatching { ensureMossPromptCodes(engine, ref, transcriptFor(profile = null)) }
                            .onFailure { Log.w(TAG, "MOSS reference pre-encode failed; will retry on synthesis", it) }
                    }
                }
                TtsBackend.AUDIO8_TTS -> {
                    val engine = VoiceCloneEngine(applicationContext)
                    engine.load()
                    audio8 = engine
                    loadMs = (SystemClock.elapsedRealtimeNanos() - started) / 1e6
                    Log.i(TAG, "LOAD done backend=Audio8 ms=" + fmt(loadMs))
                    logMemory("audio8_loaded")
                }
            }
            Unit
        })
        loadFuture = future
        return future
    }

    private fun awaitLoaded() {
        if (isReady()) return
        val future: Future<Unit>
        synchronized(loadLock) {
            if (isReady()) return
            if (!isModelDownloaded(backend)) throw ModelNotDownloadedException(backend)
            val existing = loadFuture
            future = if (existing != null && !existing.isDone) existing else startLoadLocked()
        }
        try {
            future.get()
        } catch (e: ExecutionException) {
            throw e.cause ?: e
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            throw CancellationException("interrupted while loading the model")
        }
    }

    /** Returns null for the built-in voice; user codes are cached by reference-WAV SHA-256. */
    private fun resolveMossPrompt(profile: VoiceProfile, engine: MossTtsEngine): List<IntArray>? {
        if (profile.mossBuiltin) return null
        val path = profile.referenceAudioPath ?: return null
        val ref = File(path)
        if (!ref.isFile) {
            Log.w(TAG, "reference WAV missing for " + profile.id + "; using built-in MOSS voice")
            return null
        }
        return ensureMossPromptCodes(engine, ref, profile.transcript)
    }

    private fun ensureMossPromptCodes(engine: MossTtsEngine, ref: File, transcript: String): List<IntArray> {
        val sha = VoiceProfileStore.referenceSha256(ref)
        val cached = VoiceProfileStore.loadMossCodes(this, sha)
        if (cached != null) return cached
        val t0 = SystemClock.elapsedRealtimeNanos()
        val codes = engine.encodeReference(ref)
        VoiceProfileStore.saveMossCodes(this, sha, codes, transcript)
        Log.i(
            TAG,
            "MOSS user reference encoded frames=" + codes.size + " ms=" +
                fmt((SystemClock.elapsedRealtimeNanos() - t0) / 1e6),
        )
        return codes
    }

    private fun transcriptFor(profile: VoiceProfile?): String =
        profile?.transcript ?: runCatching {
            VoiceProfileStore.load(this, VoiceProfileStore.MY_VOICE_ID, TtsBackend.MOSS_TTS_NANO)?.transcript
        }.getOrNull().orEmpty()

    private fun logMemory(stage: String) {
        runCatching {
            val info = Debug.MemoryInfo()
            Debug.getMemoryInfo(info)
            Log.i(
                TAG,
                "MEM stage=" + stage + " pss_mb=" + (info.totalPss / 1024) +
                    " private_dirty_mb=" + (info.totalPrivateDirty / 1024),
            )
        }
    }

    private fun fmt(v: Double): String = String.format(Locale.US, "%.1f", v)

    private companion object {
        const val TAG = "VoiceCloneTts"
        const val MOSS_SAMPLE_RATE = 48_000
    }
}
