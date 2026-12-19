// SPDX-License-Identifier: Apache-2.0
package com.talkbackvoiceclone.tts

import android.media.AudioFormat
import android.os.SystemClock
import android.speech.tts.SynthesisCallback
import android.speech.tts.SynthesisRequest
import android.speech.tts.TextToSpeech
import android.speech.tts.TextToSpeechService
import android.speech.tts.Voice
import android.util.Log
import com.talkbackvoiceclone.tts.audio8.Audio8Engine
import java.util.Locale
import java.util.concurrent.Callable
import java.util.concurrent.CancellationException
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Android TTS engine backed by Audio8-TTS-Realistic.
 *
 * onSynthesizeText() starts the audio callback immediately, waits for the one-time LiteRT
 * load if necessary, then streams 16-bit PCM as the model decodes it. Voice profiles and
 * the model store live in app-private storage shared with the recording UI.
 *
 * This service runs in the ":tts" process (see AndroidManifest.xml) so the ~2 GB model
 * working set is isolated from the configuration app.
 */
class VoiceCloneTtsService : TextToSpeechService() {

    private lateinit var engine: VoiceCloneEngine
    private val initExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "VoiceCloneTts-init").apply { isDaemon = true }
    }
    private val loadLock = Any()

    @Volatile private var loadFuture: Future<VoiceCloneEngine.LoadReport>? = null
    @Volatile private var activeVoice: VoiceProfile? = null
    @Volatile private var currentLanguage: Array<String>? = null
    @Volatile private var currentCancel: AtomicBoolean? = null
    @Volatile private var stopped = false

    override fun onCreate() {
        super.onCreate()
        engine = VoiceCloneEngine(applicationContext)
        // Load off the main thread. The first synthesis waits for this task and logs the
        // elapsed cold-load time inside the TTFA line.
        ensureLoadStarted()
    }

    override fun onDestroy() {
        engine.cancel()
        runCatching { engine.close() }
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
            VoiceProfileStore.available(this).map { profile ->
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
        if (VoiceProfileStore.resolve(this, voiceName) != null) TextToSpeech.SUCCESS else TextToSpeech.ERROR

    override fun onLoadVoice(voiceName: String?): Int {
        val profile = VoiceProfileStore.resolve(this, voiceName)
        return if (profile == null) {
            Log.w(TAG, "onLoadVoice rejected: " + voiceName)
            TextToSpeech.ERROR
        } else {
            activeVoice = profile
            Log.i(TAG, "onLoadVoice id=" + profile.id + " name=" + profile.displayName)
            TextToSpeech.SUCCESS
        }
    }

    override fun onGetDefaultVoiceNameFor(lang: String?, country: String?, variant: String?): String? {
        if (!LanguageSupport.isSupported(lang)) return null
        val profiles = VoiceProfileStore.available(this)
        if (profiles.isEmpty()) return null
        // The user's cloned voice is preferred for every supported language; Audio8 is
        // multilingual. Bundled voices are only a fallback before the first recording.
        val user = profiles.firstOrNull { !it.bundled }
        if (user != null) return user.displayName
        val requested = LanguageSupport.localeFor(lang, country)
        return (profiles.firstOrNull { it.locale.language == requested.language } ?: profiles.first()).displayName
    }

    override fun onSynthesizeText(request: SynthesisRequest, callback: SynthesisCallback) {
        val text = request.charSequenceText?.toString().orEmpty()
        if (text.isBlank()) {
            callback.error(TextToSpeech.ERROR_INVALID_REQUEST)
            return
        }
        stopped = false
        val cancel = AtomicBoolean(false)
        currentCancel = cancel
        callback.start(Audio8Engine.SR, AudioFormat.ENCODING_PCM_16BIT, 1)
        val startNs = SystemClock.elapsedRealtimeNanos()

        var firstAudioNs = 0L
        var audioBytes = 0
        var firstLogged = false

        val requested = if (request.voiceName.isNullOrBlank()) {
            activeVoice
        } else {
            VoiceProfileStore.resolve(this, request.voiceName) ?: activeVoice
        }
        val profile = requested ?: VoiceProfileStore.defaultProfile(this)
        if (profile == null) {
            Log.e(TAG, "No voice profile installed")
            callback.error(TextToSpeech.ERROR_NOT_INSTALLED_YET)
            return
        }

        try {
            val load = awaitLoaded()
            if (cancel.get() || stopped) throw CancellationException("stopped before synthesis")
            val synthStartNs = SystemClock.elapsedRealtimeNanos()
            var chunks = 0

            val report = engine.synthesizeStreaming(text, profile, cancel) { pcm ->
                if (pcm.isEmpty()) return@synthesizeStreaming
                chunks++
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
                        "first_audio_ms=" + fmt((firstAudioNs - startNs) / 1e6) +
                            " load_ms=" + fmt(load.loadMs) +
                            " voice=" + profile.id +
                            " text_chars=" + text.length,
                    )
                }
            }
            if (cancel.get() || stopped) throw CancellationException("stopped during synthesis")
            callback.done()

            val synthMs = (SystemClock.elapsedRealtimeNanos() - synthStartNs) / 1e6
            val audioSeconds = audioBytes / 2.0 / Audio8Engine.SR
            val rtf = if (audioSeconds > 0.0) (synthMs / 1000.0) / audioSeconds else Double.NaN
            val rtfCompute = if (audioSeconds > 0.0) (report.computeMs / 1000.0) / audioSeconds else Double.NaN
            Log.i(
                "RTF",
                "rtf=" + fmt(rtf) +
                    " rtf_compute=" + fmt(rtfCompute) +
                    " synth_ms=" + fmt(synthMs) +
                    " compute_ms=" + fmt(report.computeMs) +
                    " audio_s=" + fmt(audioSeconds) +
                    " chunks=" + report.textChunks +
                    " frames=" + report.frames +
                    " codec=" + report.codecBackend,
            )
            Log.i(
                TAG,
                "SYNTH text_chars=" + text.length +
                    " voice=" + profile.id +
                    " chunks=" + report.textChunks +
                    " audio_chunks=" + chunks +
                    " frames=" + report.frames +
                    " codec=" + report.codecBackend +
                    " stopped_by=" + report.stoppedBy +
                    " first_audio_ms=" + fmt(if (firstAudioNs == 0L) Double.NaN else (firstAudioNs - startNs) / 1e6) +
                    " synth_ms=" + fmt(synthMs),
            )
        } catch (c: CancellationException) {
            Log.i(TAG, "SYNTH cancelled: " + c.message)
            runCatching { callback.error(TextToSpeech.ERROR_SYNTHESIS) }
        } catch (t: Throwable) {
            Log.e(TAG, "SYNTH failed", t)
            val code = if (t is ModelStore.MissingModelAssets) {
                TextToSpeech.ERROR_NOT_INSTALLED_YET
            } else {
                TextToSpeech.ERROR_SYNTHESIS
            }
            runCatching { callback.error(code) }
        } finally {
            if (currentCancel === cancel) currentCancel = null
        }
    }

    override fun onStop() {
        stopped = true
        currentCancel?.set(true)
        runCatching { engine.cancel() }
    }

    private fun ensureLoadStarted(): Future<VoiceCloneEngine.LoadReport> {
        synchronized(loadLock) {
            loadFuture?.let { return it }
            val f = initExecutor.submit(Callable { engine.load() })
            loadFuture = f
            return f
        }
    }

    private fun awaitLoaded(): VoiceCloneEngine.LoadReport {
        val f = ensureLoadStarted()
        try {
            return f.get()
        } catch (e: ExecutionException) {
            synchronized(loadLock) {
                if (loadFuture === f) loadFuture = null
            }
            throw e.cause ?: e
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            throw CancellationException("interrupted while loading the model")
        }
    }

    private fun fmt(v: Double): String = String.format(Locale.US, "%.1f", v)

    private companion object {
        const val TAG = "VoiceCloneTts"
    }
}
