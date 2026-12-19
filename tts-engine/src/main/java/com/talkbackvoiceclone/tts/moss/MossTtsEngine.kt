// SPDX-License-Identifier: Apache-2.0
package com.talkbackvoiceclone.tts.moss

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OnnxTensorLike
import ai.onnxruntime.OnnxValue
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.os.SystemClock
import android.util.Log
import com.talkbackvoiceclone.tts.ProsodyHint
import com.talkbackvoiceclone.tts.ProsodyProcessor
import com.talkbackvoiceclone.tts.StreamingTextChunker
import com.talkbackvoiceclone.tts.audio8.Wav
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.nio.FloatBuffer
import java.nio.IntBuffer
import java.util.Locale
import java.util.Random
import java.util.concurrent.CancellationException
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.floor
import kotlin.math.min

/**
 * MOSS-TTS-Nano (100M, INT8 ONNX) on-device engine with zero-shot voice cloning.
 *
 * Layout of [modelDir] (downloaded by the app's ModelManager):
 *   moss_tts_prefill.onnx, moss_tts_decode_step.onnx,
 *   moss_tts_local_fixed_sampled_frame.onnx,
 *   moss_tts_global_shared_int8.data, moss_tts_local_fixed_sampled_frame_int8.data,
 *   tokenizer.model, browser_poc_manifest.json, tts_browser_onnx_meta.json,
 *   moss_audio_tokenizer_{encode,decode_step}.onnx and their .data files,
 *   codec_browser_onnx_meta.json.
 *
 * Streaming path: prefill the prompt once, then for every generated frame run the local
 * sampler, decode_step with its 24 KV tensors, and feed frames to the codec decode_step
 * session. Codec frames are emitted to [callback] as soon as they are decoded.
 */
class MossTtsEngine(
    private val modelDir: File,
    val threads: Int = 4,
    val maxFrames: Int = 375,
    highPerformance: Boolean = false,
) : AutoCloseable {

    class MissingModelException(val dir: File, val missing: List<String>) : IllegalStateException(
        "MOSS-TTS-Nano model is not downloaded in " + dir.path + " (missing: " + missing.joinToString(", ") + ")",
    )

    class MissingReferenceTextException :
        IllegalArgumentException("La transcripción exacta de la referencia (ref_text) es obligatoria para clonar la voz.")

    data class SynthesisReport(
        val textChunks: Int,
        val frames: Int,
        val audioSamples: Int,
        val firstAudioMs: Double,
        val wallMs: Double,
        val computeMs: Double,
        val codecMs: Double,
        val textTokenCount: Int,
    )

    private val env: OrtEnvironment = OrtEnvironment.getEnvironment()
    private val sessionOptions = ArrayList<OrtSession.SessionOptions>()

    private val manifest: JSONObject
    private val ttsConfig: TtsConfig
    private val promptTemplates: PromptTemplates
    private val builtinVoices: List<BuiltinVoice>
    private val decodeInputNames: List<String>
    private val decodeOutputNames: List<String>
    private val codecSampleRate: Int
    private val numQuantizers: Int
    private val codebookSize: Int
    private val transformerSpecs: List<TransformerSpec>
    private val attentionSpecs: List<AttentionSpec>
    private val tokenizer: SentencePieceTokenizer
    private val rngSeedBase: Long = 20261219L
    private val resetLock = Any()

    private val prefillSession: OrtSession
    private val decodeSession: OrtSession
    private val localFrameSession: OrtSession
    private val codecDecodeSession: OrtSession
    private val codecState: CodecStreamingState

    @Volatile private var closed = false

    val sampleRate: Int get() = codecSampleRate

    init {
        val missing = REQUIRED_FILES.filter { !File(modelDir, it).isFile }
        if (missing.isNotEmpty()) throw MissingModelException(modelDir, missing)
        manifest = JSONObject(File(modelDir, "browser_poc_manifest.json").readText(Charsets.UTF_8))
        val ttsConfigJson = manifest.getJSONObject("tts_config")
        ttsConfig = TtsConfig.fromJson(ttsConfigJson)
        promptTemplates = PromptTemplates.fromJson(manifest.getJSONObject("prompt_templates"))
        builtinVoices = parseBuiltinVoices(manifest.optJSONArray("builtin_voices"))
        val ttsMeta = JSONObject(File(modelDir, "tts_browser_onnx_meta.json").readText(Charsets.UTF_8))
        val onnx = ttsMeta.getJSONObject("onnx")
        decodeInputNames = onnx.getJSONArray("decode_input_names").toStringList()
        decodeOutputNames = onnx.getJSONArray("decode_output_names").toStringList()
        val codecMeta = JSONObject(File(modelDir, "codec_browser_onnx_meta.json").readText(Charsets.UTF_8))
        val codecConfig = codecMeta.getJSONObject("codec_config")
        codecSampleRate = codecConfig.getInt("sample_rate")
        numQuantizers = codecConfig.getInt("num_quantizers")
        codebookSize = ttsConfig.audioCodebookSizes.firstOrNull() ?: 1024
        val streaming = codecMeta.getJSONObject("streaming_decode")
        transformerSpecs = parseTransformerSpecs(streaming.optJSONArray("transformer_offsets"))
        attentionSpecs = parseAttentionSpecs(streaming.optJSONArray("attention_caches"))
        tokenizer = SentencePieceTokenizer(File(modelDir, "tokenizer.model"))

        // Optimized graphs duplicate their initializers in the native heap. The decode
        // and local graphs are worth that cost because they run once per frame; prefill
        // and the codec decode run rarely, so they use NO_OPT to keep PSS down.
        prefillSession = createSession("moss_tts_prefill.onnx", OrtSession.SessionOptions.OptLevel.NO_OPT)
        val frameLevel = if (highPerformance) {
            OrtSession.SessionOptions.OptLevel.ALL_OPT
        } else {
            OrtSession.SessionOptions.OptLevel.NO_OPT
        }
        decodeSession = createSession("moss_tts_decode_step.onnx", frameLevel)
        localFrameSession = createSession(
            "moss_tts_local_fixed_sampled_frame.onnx",
            frameLevel,
        )
        codecDecodeSession = createSession(
            "moss_audio_tokenizer_decode_step.onnx",
            OrtSession.SessionOptions.OptLevel.NO_OPT,
        )
        codecState = CodecStreamingState()
    }

    private fun createSession(name: String, level: OrtSession.SessionOptions.OptLevel): OrtSession {
        val file = File(modelDir, name)
        check(file.isFile) { "Missing ONNX file: " + file.path }
        val options = newOptions(level)
        sessionOptions.add(options)
        return env.createSession(file.absolutePath, options)
    }

    private fun newOptions(level: OrtSession.SessionOptions.OptLevel): OrtSession.SessionOptions =
        OrtSession.SessionOptions().apply {
            setOptimizationLevel(level)
            setIntraOpNumThreads(threads.coerceAtLeast(1))
            setInterOpNumThreads(1)
            setCPUArenaAllocator(false)
            setMemoryPatternOptimization(false)
        }


    /** Loads and warms every steady-state graph; the codec encoder stays lazy. */
    fun warmUp() {
        val started = nowNs()
        val prompt = builtinPrompt()
        val ids = tokenizer.encode("Hello.")
        val rows = buildRows(prompt, ids)
        val state = prefill(rows)
        try {
            val local = runLocalFrame(state.globalHidden, emptySeenMask(), Random(1L))
            if (local.continueGeneration) {
                val row = IntArray(rows[0].size)
                row[0] = ttsConfig.audioAssistantSlotTokenId
                for (q in 0 until numQuantizers) row[q + 1] = local.frame[q]
                val next = decodeStepInto(state.past, state.pastValidLengths, row, state.globalHidden)
                next.globalHidden.close()
                next.past?.close()
            } else {
                state.globalHidden.close()
            }
            state.past?.close()
            codecState.reset()
            val first = codecState.run(listOf(IntArray(numQuantizers)))
            if (first != null) Log.i(TAG, "WARMUP codec audio_samples=" + first.size)
            codecState.reset()
        } finally {
            runCatching { state.globalHidden.close() }
            runCatching { state.past?.close() }
        }
        Log.i(TAG, "WARMUP ms=" + fmt(ms(nowNs() - started)))
    }

    /**
     * Synthesizes [text] and emits mono 16-bit PCM chunks at [sampleRate].
     * [promptCodes] is a list of codec frames [16] for the cloned voice; null selects the
     * built-in voice from browser_poc_manifest.json. Cloning requires the exact
     * [refText] of the reference recording; a blank transcript is rejected.
     * [prosody] is applied acoustically after the codec (the ONNX graphs have no
     * emotion/prosody inputs).
     */
    fun synthesizeStreaming(
        text: String,
        promptCodes: List<IntArray>?,
        refText: String?,
        cancel: AtomicBoolean?,
        callback: (ByteArray) -> Unit,
        prosody: ProsodyHint = ProsodyHint(),
    ): SynthesisReport = synchronized(resetLock) {
        check(!closed) { "MossTtsEngine is closed" }
        val clean = text.trim()
        require(clean.isNotEmpty()) { "empty text" }
        val cloning = promptCodes?.isNotEmpty() == true
        if (cloning && refText.isNullOrBlank()) throw MissingReferenceTextException()
        com.talkbackvoiceclone.tts.MossPromptRules.requireReferenceText(promptCodes, refText)
        val refCodes = if (cloning) promptCodes!! else builtinPrompt()
        val chunks = StreamingTextChunker.split(clean, { tokenizer.encode(it).size }, MAX_TEXT_TOKENS)
        require(chunks.isNotEmpty()) { "the text chunker produced no chunks" }

        val started = nowNs()
        var firstAudioNs = 0L
        var audioSamples = 0
        var totalFrames = 0
        var callbackNs = 0L
        var tokenCount = 0
        val token = cancel ?: AtomicBoolean(false)

        fun emit(samples: FloatArray) {
            if (samples.isEmpty()) return
            if (token.get()) throw CancellationException("synthesis cancelled")
            if (firstAudioNs == 0L) firstAudioNs = nowNs()
            val styled = ProsodyProcessor.process(samples, codecSampleRate, prosody)
            if (styled.isEmpty()) return
            val pcm = Wav.floatToPcm16(styled)
            audioSamples += styled.size
            val c0 = nowNs()
            callback(pcm)
            callbackNs += nowNs() - c0
        }

        for ((chunkIndex, chunk) in chunks.withIndex()) {
            if (token.get()) throw CancellationException("synthesis cancelled before chunk " + chunkIndex)
            val ids = tokenizer.encode(chunk)
            if (ids.isEmpty()) continue
            tokenCount += ids.size
            totalFrames += generateChunk(ids, refCodes, token) { samples -> emit(samples) }
            if (chunkIndex < chunks.size - 1) {
                // Short pause between chunks, as in the reference runtime.
                emit(FloatArray(INTER_CHUNK_PAUSE_SAMPLES))
            }
        }
        if (audioSamples == 0) error("the model produced no audio")
        val end = nowNs()
        val wallMs = ms(end - started)
        val callbackMs = callbackNs / 1e6
        val result = SynthesisReport(
            textChunks = chunks.size,
            frames = totalFrames,
            audioSamples = audioSamples,
            firstAudioMs = if (firstAudioNs == 0L) Double.NaN else ms(firstAudioNs - started),
            wallMs = wallMs,
            computeMs = wallMs - callbackMs,
            codecMs = 0.0,
            textTokenCount = tokenCount,
        )
        Log.i(
            TAG,
            "SYNTH chunks=" + chunks.size + " tokens=" + tokenCount + " frames=" + totalFrames +
                " audio_s=" + fmt(audioSamples / codecSampleRate.toDouble()) +
                " first_audio_ms=" + fmt(result.firstAudioMs) + " wall_ms=" + fmt(wallMs) +
                " compute_ms=" + fmt(result.computeMs) + " codec_ms=" + fmt(result.codecMs) +
                " cloning=" + cloning + " ref_text_chars=" + (refText?.length ?: 0) +
                " emotion=" + prosody.emotion.id + " prosody_rate=" + fmt2(prosody.rate.toDouble()) +
                " prosody_pitch=" + fmt2(prosody.pitch.toDouble()) +
                " emotion_detail=(" + fmt2(prosody.valence.toDouble()) + "," +
                fmt2(prosody.arousal.toDouble()) + "," + fmt2(prosody.intensity.toDouble()) + ")",
        )
        result
    }

    // ---------------- generation ----------------

    private data class PrefillState(
        val globalHidden: OnnxTensor,
        val past: OrtSession.Result?,
        val pastValidLengths: Int,
    )

    private data class LocalFrame(val continueGeneration: Boolean, val frame: IntArray)

    private inner class DecodeStepState(
        val globalHidden: OnnxTensor,
        val past: OrtSession.Result,
        val pastValidLengths: Int,
    )

    private fun generateChunk(
        textTokenIds: IntArray,
        refCodes: List<IntArray>,
        cancel: AtomicBoolean,
        onAudio: (FloatArray) -> Unit,
    ): Int {
        val rows = buildRows(refCodes, textTokenIds)
        val prefillStart = nowNs()
        val initial = prefill(rows)
        val prefillMs = ms(nowNs() - prefillStart)
        val loopStart = nowNs()
        var codecNs = 0L
        var globalHidden = initial.globalHidden
        var past: OrtSession.Result? = initial.past
        var pastValidLengths = initial.pastValidLengths
        var frames = 0
        val pending = ArrayList<IntArray>()
        val seenSets = Array(numQuantizers) { HashSet<Int>() }
        val random = Random(rngSeedBase + textTokenIds.size)
        var nextEmitAt = FIRST_CODEC_CHUNK_FRAMES
        try {
            val limit = min(maxFrames, MAX_FRAMES).coerceAtLeast(1)
            while (frames < limit) {
                if (cancel.get()) throw CancellationException("synthesis cancelled at frame " + frames)
                val local = runLocalFrame(globalHidden, seenMask(seenSets), random)
                if (!local.continueGeneration) break
                for (q in 0 until numQuantizers) seenSets[q].add(local.frame[q])
                pending.add(local.frame)
                frames++
                if (pending.size >= nextEmitAt) {
                    val chunk = ArrayList<IntArray>(pending)
                    pending.clear()
                    val c0 = nowNs()
                    val audio = codecState.run(chunk)
                    codecNs += nowNs() - c0
                    if (audio != null && audio.isNotEmpty()) onAudio(audio)
                    nextEmitAt = NEXT_CODEC_CHUNK_FRAMES
                }
                val row = IntArray(rows[0].size)
                row[0] = ttsConfig.audioAssistantSlotTokenId
                for (q in 0 until numQuantizers) row[q + 1] = local.frame[q]
                val next = decodeStepInto(past, pastValidLengths, row, globalHidden)
                past?.close()
                globalHidden = next.globalHidden
                past = next.past
                pastValidLengths = next.pastValidLengths
            }
            if (pending.isNotEmpty()) {
                val chunk = ArrayList<IntArray>(pending)
                pending.clear()
                val c0 = nowNs()
                val audio = codecState.run(chunk)
                codecNs += nowNs() - c0
                if (audio != null && audio.isNotEmpty()) onAudio(audio)
            }
            Log.i(
                TAG,
                "CHUNK prompt_len=" + rows.size + " text_tokens=" + textTokenIds.size +
                    " frames=" + frames + " prefill_ms=" + fmt(prefillMs) +
                    " loop_ms=" + fmt(ms(nowNs() - loopStart)) + " codec_ms=" + fmt(codecNs / 1e6),
            )
        } finally {
            globalHidden.close()
            past?.close()
            codecState.reset()
        }
        return frames
    }

    private fun prefill(rows: Array<IntArray>): PrefillState {
        val seqLen = rows.size
        val width = rows[0].size
        val flat = IntArray(seqLen * width)
        var o = 0
        for (row in rows) for (v in row) flat[o++] = v
        val mask = IntArray(seqLen) { 1 }
        val idsTensor = intTensor(flat, longArrayOf(1, seqLen.toLong(), width.toLong()))
        val maskTensor = intTensor(mask, longArrayOf(1, seqLen.toLong()))
        val outputs = try {
            prefillSession.run(mapOf("input_ids" to idsTensor, "attention_mask" to maskTensor))
        } finally {
            idsTensor.close()
            maskTensor.close()
        }
        val hidden = extractLastHidden(outputs.requiredTensor("global_hidden"))
        return PrefillState(hidden, outputs, seqLen)
    }

    private fun runLocalFrame(globalHidden: OnnxTensor, seenMask: IntArray, random: Random): LocalFrame {
        val seen = intTensor(seenMask, longArrayOf(1, numQuantizers.toLong(), codebookSize.toLong()))
        val assistantU = floatTensor(
            floatArrayOf(random.nextDouble().coerceIn(1e-6, 1.0 - 1e-6).toFloat()),
            longArrayOf(1),
        )
        val audioU = floatTensor(
            FloatArray(numQuantizers) { random.nextDouble().coerceIn(1e-6, 1.0 - 1e-6).toFloat() },
            longArrayOf(1, numQuantizers.toLong()),
        )
        try {
            localFrameSession.run(
                mapOf(
                    "global_hidden" to globalHidden,
                    "repetition_seen_mask" to seen,
                    "assistant_random_u" to assistantU,
                    "audio_random_u" to audioU,
                ),
            ).use { result ->
                val cont = flattenInts(result.requiredTensor("should_continue").value).firstOrNull() ?: 0
                val frame = flattenInts(result.requiredTensor("frame_token_ids").value)
                return LocalFrame(cont > 0, if (frame.size >= numQuantizers) frame.copyOf(numQuantizers) else frame.copyOf(numQuantizers))
            }
        } finally {
            seen.close()
            assistantU.close()
            audioU.close()
        }
    }

    private fun decodeStepInto(
        previousPast: OrtSession.Result?,
        pastValidLengths: Int,
        row: IntArray,
        previousHidden: OnnxTensor,
    ): DecodeStepState {
        checkNotNull(previousPast) { "missing decode KV cache" }
        val inputIds = intTensor(row, longArrayOf(1, 1, row.size.toLong()))
        val pastLength = intTensor(intArrayOf(pastValidLengths), longArrayOf(1))
        try {
            val feeds = LinkedHashMap<String, OnnxTensorLike>()
            feeds["input_ids"] = inputIds
            feeds["past_valid_lengths"] = pastLength
            for (i in 2 until decodeInputNames.size) {
                val outputName = decodeOutputNames[i - 1]
                feeds[decodeInputNames[i]] = previousPast.requiredTensor(outputName)
            }
            val outputs = decodeSession.run(feeds)
            val hidden = extractLastHidden(outputs.requiredTensor("global_hidden"))
            previousHidden.close()
            return DecodeStepState(hidden, outputs, pastValidLengths + 1)
        } finally {
            inputIds.close()
            pastLength.close()
        }
    }

    // ---------------- codec streaming ----------------

    private inner class CodecStreamingState {
        private var owner: OrtSession.Result? = null
        private val initialTensors = ArrayList<OnnxTensor>()
        private var state: MutableMap<String, OnnxTensor> = HashMap()

        init {
            reset()
        }

        fun reset() {
            owner?.close()
            owner = null
            for (t in initialTensors) runCatching { t.close() }
            initialTensors.clear()
            state = HashMap()
            for (spec in transformerSpecs) {
                val t = intTensor(IntArray(prod(spec.shape)), spec.shape)
                initialTensors.add(t)
                state[spec.inputName] = t
            }
            for (spec in attentionSpecs) {
                val offset = intTensor(IntArray(prod(spec.offsetShape)), spec.offsetShape)
                val keys = floatTensor(FloatArray(prod(spec.cacheShape)), spec.cacheShape)
                val values = floatTensor(FloatArray(prod(spec.cacheShape)), spec.cacheShape)
                val positions = intTensor(IntArray(prod(spec.positionsShape)) { -1 }, spec.positionsShape)
                initialTensors.addAll(listOf(offset, keys, values, positions))
                state[spec.offsetInputName] = offset
                state[spec.cachedKeysInputName] = keys
                state[spec.cachedValuesInputName] = values
                state[spec.cachedPositionsInputName] = positions
            }
        }

        fun run(frames: List<IntArray>): FloatArray? {
            if (frames.isEmpty()) return null
            val count = frames.size
            val codes = IntArray(count * numQuantizers)
            var o = 0
            for (frame in frames) {
                for (q in 0 until numQuantizers) codes[o++] = if (q < frame.size) frame[q] else 0
            }
            val codesTensor = intTensor(codes, longArrayOf(1, count.toLong(), numQuantizers.toLong()))
            val lengthsTensor = intTensor(intArrayOf(count), longArrayOf(1))
            val feeds = HashMap<String, OnnxTensorLike>(state.size + 2)
            feeds.putAll(state)
            feeds["audio_codes"] = codesTensor
            feeds["audio_code_lengths"] = lengthsTensor
            val result = try {
                codecDecodeSession.run(feeds)
            } finally {
                codesTensor.close()
                lengthsTensor.close()
            }
            val audio = try {
                readMonoAudio(result)
            } catch (t: Throwable) {
                result.close()
                throw t
            }
            // Previous state tensors are owned by the previous Result (or the initial set).
            owner?.close()
            owner = null
            for (t in initialTensors) runCatching { t.close() }
            initialTensors.clear()
            owner = result
            val next = HashMap<String, OnnxTensor>()
            for (spec in transformerSpecs) next[spec.inputName] = result.requiredTensor(spec.outputName)
            for (spec in attentionSpecs) {
                next[spec.offsetInputName] = result.requiredTensor(spec.offsetOutputName)
                next[spec.cachedKeysInputName] = result.requiredTensor(spec.cachedKeysOutputName)
                next[spec.cachedValuesInputName] = result.requiredTensor(spec.cachedValuesOutputName)
                next[spec.cachedPositionsInputName] = result.requiredTensor(spec.cachedPositionsOutputName)
            }
            state = next
            return audio
        }

        fun close() {
            owner?.close()
            owner = null
            for (t in initialTensors) runCatching { t.close() }
            initialTensors.clear()
        }
    }

    private fun readMonoAudio(result: OrtSession.Result): FloatArray? {
        val length = flattenInts(result.requiredTensor("audio_lengths").value).firstOrNull() ?: 0
        if (length <= 0) return null
        val audioValue = result.requiredTensor("audio").value
        val batch = (audioValue as Array<*>)[0] as Array<*>
        val channels = batch.map { it as FloatArray }
        val n = min(length, channels.minOfOrNull { it.size } ?: 0)
        if (n <= 0) return null
        return FloatArray(n) { i ->
            var sum = 0f
            for (c in channels) sum += c[i]
            sum / channels.size
        }
    }

    // ---------------- voice reference encoding ----------------

    /**
     * Encodes a reference WAV into MOSS audio-code frames using the codec encoder graph.
     * The encoder session is created for this call and closed immediately to keep the
     * resident footprint low.
     */
    fun encodeReference(wavFile: File): List<IntArray> {
        val (mono, sourceRate) = Wav.monoFloat(wavFile)
        require(mono.isNotEmpty()) { "reference audio is empty" }
        val mono48 = if (sourceRate == codecSampleRate) mono else resampleLinear(mono, sourceRate, codecSampleRate)
        val validation = com.talkbackvoiceclone.tts.ReferenceRules.validate(mono48.size, codecSampleRate)
        require(validation.ok) { validation.message ?: "La referencia debe durar entre 10 y 30 s." }
        val n = mono48.size
        // The codec encoder materializes activations proportional to its input length.
        // A single 26 s pass exceeded the memory budget of a 6 GB phone (system LMK kill);
        // 10 s passes stay around 500 MB. Longer references are therefore encoded in
        // consecutive 10 s windows and the code frames are concatenated. This is a
        // documented trade-off: there can be a small seam every 10 s of the prompt.
        val maxChunk = codecSampleRate * REFERENCE_CHUNK_SECONDS
        val overlapSamples = codecSampleRate * REFERENCE_OVERLAP_SECONDS
        val frames = ArrayList<IntArray>(n / (codecSampleRate / 13) + 8)
        val t0 = nowNs()
        val sessionOptions = OrtSession.SessionOptions().apply {
            setOptimizationLevel(OrtSession.SessionOptions.OptLevel.NO_OPT)
            setIntraOpNumThreads(threads.coerceAtLeast(1))
            setInterOpNumThreads(1)
            setCPUArenaAllocator(false)
            setMemoryPatternOptimization(false)
        }
        var session: OrtSession? = null
        try {
            session = env.createSession(File(modelDir, "moss_audio_tokenizer_encode.onnx").absolutePath, sessionOptions)
            var offset = 0
            var chunkIndex = 0
            val quantizers = numQuantizers
            val samplesPerFrame = 3840
            while (offset < n) {
                val size = min(maxChunk, n - offset)
                val stereo = FloatArray(2 * size)
                System.arraycopy(mono48, offset, stereo, 0, size)
                System.arraycopy(mono48, offset, stereo, size, size)
                var waveform: OnnxTensor? = null
                var lengths: OnnxTensor? = null
                try {
                    waveform = floatTensor(stereo, longArrayOf(1, 2, size.toLong()))
                    lengths = intTensor(intArrayOf(size), longArrayOf(1))
                    session.run(mapOf("waveform" to waveform, "input_lengths" to lengths)).use { result ->
                        val codesRaw = flattenInts(result.requiredTensor("audio_codes").value)
                        val codeLength = flattenInts(result.requiredTensor("audio_code_lengths").value).firstOrNull() ?: 0
                        require(codeLength > 0) { "codec encoder returned no codes" }
                        require(codesRaw.size >= codeLength * quantizers) { "unexpected audio_codes shape" }
                        // Each window restates the last 2 s of the previous one; those
                        // repeated frames are dropped so the prompt stays continuous.
                        val drop = if (offset == 0) 0 else (overlapSamples / samplesPerFrame)
                        for (f in drop until codeLength) {
                            frames.add(IntArray(quantizers) { q -> codesRaw[f * quantizers + q] })
                        }
                        Log.i(
                            TAG,
                            "ENCODE chunk=" + chunkIndex + " samples=" + size + " frames=" + codeLength +
                                " ms=" + fmt(ms(nowNs() - t0)),
                        )
                    }
                } finally {
                    waveform?.close()
                    lengths?.close()
                }
                if (offset + size >= n) break
                offset += size - overlapSamples
                chunkIndex++
            }
        } finally {
            session?.close()
            sessionOptions.close()
        }
        Log.i(
            TAG,
            "ENCODE reference source_rate=" + sourceRate + " samples_48k=" + n + " frames=" + frames.size +
                " chunks=" + ((n + maxChunk - 1) / maxChunk) + " ms=" + fmt(ms(nowNs() - t0)),
        )
        return frames
    }

    // ---------------- prompt / rows ----------------

    private fun builtinPrompt(): List<IntArray> {
        val v = builtinVoices.firstOrNull { it.name == "Junhao" && it.frames.isNotEmpty() }
            ?: builtinVoices.firstOrNull { it.frames.isNotEmpty() }
        return v?.frames ?: error("browser_poc_manifest.json has no builtin voice codes")
    }

    val builtinVoiceNames: List<String> get() = builtinVoices.map { it.name }

    private fun buildRows(refCodes: List<IntArray>, textTokenIds: IntArray): Array<IntArray> {
        val prefix = promptTemplates.userPromptPrefixTokenIds + ttsConfig.audioStartTokenId
        val suffix = intArrayOf(ttsConfig.audioEndTokenId) +
            promptTemplates.userPromptAfterReferenceTokenIds +
            textTokenIds +
            promptTemplates.assistantPromptPrefixTokenIds +
            intArrayOf(ttsConfig.audioStartTokenId)
        val rows = ArrayList<IntArray>(prefix.size + refCodes.size + suffix.size)
        for (t in prefix) rows.add(textRow(t))
        for (frame in refCodes) rows.add(audioRow(frame, ttsConfig.audioUserSlotTokenId))
        for (t in suffix) rows.add(textRow(t))
        return rows.toTypedArray()
    }

    private fun textRow(token: Int): IntArray {
        val row = IntArray(ttsConfig.nVq + 1) { ttsConfig.audioPadTokenId }
        row[0] = token
        return row
    }

    private fun audioRow(frame: IntArray, slot: Int): IntArray {
        val row = IntArray(ttsConfig.nVq + 1) { ttsConfig.audioPadTokenId }
        row[0] = slot
        for (q in 0 until min(frame.size, ttsConfig.nVq)) row[q + 1] = frame[q]
        return row
    }

    private fun emptySeenMask() = IntArray(numQuantizers * codebookSize)

    private fun seenMask(sets: Array<HashSet<Int>>): IntArray {
        val mask = IntArray(numQuantizers * codebookSize)
        for (q in 0 until numQuantizers) {
            val offset = q * codebookSize
            for (t in sets[q]) if (t in 0 until codebookSize) mask[offset + t] = 1
        }
        return mask
    }

    override fun close() {
        if (closed) return
        closed = true
        runCatching { codecState.close() }
        runCatching { prefillSession.close() }
        runCatching { decodeSession.close() }
        runCatching { localFrameSession.close() }
        runCatching { codecDecodeSession.close() }
        for (o in sessionOptions) runCatching { o.close() }
        sessionOptions.clear()
    }

    // ---------------- tensor helpers ----------------

    private fun intTensor(data: IntArray, shape: LongArray): OnnxTensor =
        OnnxTensor.createTensor(env, IntBuffer.wrap(data), shape)

    private fun floatTensor(data: FloatArray, shape: LongArray): OnnxTensor =
        OnnxTensor.createTensor(env, FloatBuffer.wrap(data), shape)

    private fun extractLastHidden(tensor: OnnxTensor): OnnxTensor {
        val shape = tensor.info.shape
        val value = tensor.value
        val hidden: FloatArray = when (shape.size) {
            2 -> (value as Array<*>)[0] as FloatArray
            3 -> {
                val batch = (value as Array<*>)[0] as Array<*>
                batch[batch.size - 1] as FloatArray
            }
            else -> error("Unexpected global_hidden rank: " + shape.size)
        }
        return floatTensor(hidden.copyOf(), longArrayOf(1, hidden.size.toLong()))
    }

    private fun flattenInts(raw: Any?): IntArray {
        val out = ArrayList<Int>()
        fun append(v: Any?) {
            when (v) {
                is Int -> out.add(v)
                is Long -> out.add(v.toInt())
                is Short -> out.add(v.toInt())
                is Byte -> out.add(v.toInt())
                is IntArray -> for (x in v) out.add(x)
                is LongArray -> for (x in v) out.add(x.toInt())
                is ShortArray -> for (x in v) out.add(x.toInt())
                is ByteArray -> for (x in v) out.add(x.toInt())
                is Array<*> -> for (x in v) append(x)
                null -> Unit
                else -> error("Unsupported integer tensor value: " + v.javaClass)
            }
        }
        append(raw)
        return out.toIntArray()
    }

    private fun OrtSession.Result.requiredTensor(name: String): OnnxTensor {
        val value: OnnxValue = get(name).orElseThrow { IllegalStateException("Missing ONNX output: " + name) }
        return value as OnnxTensor
    }

    private fun JSONArray.toStringList(): List<String> = List(length()) { getString(it) }

    private fun parseBuiltinVoices(array: JSONArray?): List<BuiltinVoice> {
        if (array == null) return emptyList()
        val out = ArrayList<BuiltinVoice>()
        for (i in 0 until array.length()) {
            val o = array.getJSONObject(i)
            val codes = o.optJSONArray("prompt_audio_codes") ?: continue
            val frames = ArrayList<IntArray>(codes.length())
            for (f in 0 until codes.length()) {
                val row = codes.getJSONArray(f)
                frames.add(IntArray(row.length()) { row.getInt(it) })
            }
            if (frames.isNotEmpty()) out.add(BuiltinVoice(o.optString("voice", "voice$i"), frames))
        }
        return out
    }

    private fun parseTransformerSpecs(array: JSONArray?): List<TransformerSpec> {
        if (array == null) return emptyList()
        return List(array.length()) { i ->
            val o = array.getJSONObject(i)
            TransformerSpec(
                inputName = o.getString("input_name"),
                outputName = o.getString("output_name"),
                shape = o.getJSONArray("shape").toLongArray(),
            )
        }
    }

    private fun parseAttentionSpecs(array: JSONArray?): List<AttentionSpec> {
        if (array == null) return emptyList()
        return List(array.length()) { i ->
            val o = array.getJSONObject(i)
            AttentionSpec(
                offsetInputName = o.getString("offset_input_name"),
                offsetOutputName = o.getString("offset_output_name"),
                cachedKeysInputName = o.getString("cached_keys_input_name"),
                cachedKeysOutputName = o.getString("cached_keys_output_name"),
                cachedValuesInputName = o.getString("cached_values_input_name"),
                cachedValuesOutputName = o.getString("cached_values_output_name"),
                cachedPositionsInputName = o.getString("cached_positions_input_name"),
                cachedPositionsOutputName = o.getString("cached_positions_output_name"),
                offsetShape = o.getJSONArray("offset_shape").toLongArray(),
                cacheShape = o.getJSONArray("cache_shape").toLongArray(),
                positionsShape = o.getJSONArray("positions_shape").toLongArray(),
            )
        }
    }

    private fun JSONArray.toLongArray(): LongArray = LongArray(length()) { getLong(it) }

    private fun prod(shape: LongArray): Int {
        var p = 1L
        for (v in shape) p *= v
        return p.toInt()
    }

    private fun nowNs(): Long = SystemClock.elapsedRealtimeNanos()
    private fun ms(ns: Long): Double = ns / 1e6
    private fun fmt(v: Double): String = String.format(Locale.US, "%.1f", v)

    private fun fmt2(v: Double): String = String.format(Locale.US, "%.2f", v)

    private fun resampleLinear(input: FloatArray, fromRate: Int, toRate: Int): FloatArray {
        if (fromRate == toRate || input.isEmpty()) return input
        val outLen = (input.size.toLong() * toRate / fromRate).toInt().coerceAtLeast(1)
        val out = FloatArray(outLen)
        val step = fromRate.toDouble() / toRate
        for (i in 0 until outLen) {
            val pos = i * step
            val i0 = floor(pos).toInt()
            val i1 = min(i0 + 1, input.size - 1)
            val frac = (pos - i0).toFloat()
            out[i] = input[i0] * (1f - frac) + input[i1] * frac
        }
        return out
    }

    private data class TransformerSpec(val inputName: String, val outputName: String, val shape: LongArray)

    private data class AttentionSpec(
        val offsetInputName: String,
        val offsetOutputName: String,
        val cachedKeysInputName: String,
        val cachedKeysOutputName: String,
        val cachedValuesInputName: String,
        val cachedValuesOutputName: String,
        val cachedPositionsInputName: String,
        val cachedPositionsOutputName: String,
        val offsetShape: LongArray,
        val cacheShape: LongArray,
        val positionsShape: LongArray,
    )

    private data class BuiltinVoice(val name: String, val frames: List<IntArray>)

    private data class TtsConfig(
        val nVq: Int,
        val audioPadTokenId: Int,
        val audioStartTokenId: Int,
        val audioEndTokenId: Int,
        val audioUserSlotTokenId: Int,
        val audioAssistantSlotTokenId: Int,
        val audioCodebookSizes: IntArray,
    ) {
        companion object {
            fun fromJson(o: JSONObject): TtsConfig = TtsConfig(
                nVq = o.getInt("n_vq"),
                audioPadTokenId = o.getInt("audio_pad_token_id"),
                audioStartTokenId = o.getInt("audio_start_token_id"),
                audioEndTokenId = o.getInt("audio_end_token_id"),
                audioUserSlotTokenId = o.optInt("audio_user_slot_token_id", 8),
                audioAssistantSlotTokenId = o.getInt("audio_assistant_slot_token_id"),
                audioCodebookSizes = o.getJSONArray("audio_codebook_sizes").let { a -> IntArray(a.length()) { a.getInt(it) } },
            )
        }
    }

    private data class PromptTemplates(
        val userPromptPrefixTokenIds: IntArray,
        val userPromptAfterReferenceTokenIds: IntArray,
        val assistantPromptPrefixTokenIds: IntArray,
    ) {
        companion object {
            fun fromJson(o: JSONObject): PromptTemplates = PromptTemplates(
                userPromptPrefixTokenIds = o.getJSONArray("user_prompt_prefix_token_ids").let { a -> IntArray(a.length()) { a.getInt(it) } },
                userPromptAfterReferenceTokenIds = o.getJSONArray("user_prompt_after_reference_token_ids").let { a -> IntArray(a.length()) { a.getInt(it) } },
                assistantPromptPrefixTokenIds = o.getJSONArray("assistant_prompt_prefix_token_ids").let { a -> IntArray(a.length()) { a.getInt(it) } },
            )
        }
    }

    companion object {
        const val TAG = "MossTtsEngine"
        const val MAX_TEXT_TOKENS = 75
        const val MAX_FRAMES = 375
        /** Longer references are encoded in windows of this many seconds to bound memory. */
        const val REFERENCE_CHUNK_SECONDS = 10
        /** Seconds of the previous window repeated to give the encoder context at the seam. */
        const val REFERENCE_OVERLAP_SECONDS = 2
        const val FIRST_CODEC_CHUNK_FRAMES = 2
        const val NEXT_CODEC_CHUNK_FRAMES = 8
        const val INTER_CHUNK_PAUSE_SAMPLES = 48_000 * 180 / 1000

        val REQUIRED_FILES: List<String> = listOf(
            "moss_tts_prefill.onnx",
            "moss_tts_decode_step.onnx",
            "moss_tts_local_fixed_sampled_frame.onnx",
            "moss_tts_global_shared_int8.data",
            "moss_tts_local_fixed_sampled_frame_int8.data",
            "tokenizer.model",
            "browser_poc_manifest.json",
            "tts_browser_onnx_meta.json",
            "moss_audio_tokenizer_encode.onnx",
            "moss_audio_tokenizer_encode.data",
            "moss_audio_tokenizer_decode_step.onnx",
            "moss_audio_tokenizer_decode_shared.data",
            "codec_browser_onnx_meta.json",
        )

        fun isModelPresent(dir: File): Boolean {
            if (!dir.isDirectory) return false
            return REQUIRED_FILES.all { File(dir, it).isFile }
        }
    }
}
