// SPDX-License-Identifier: Apache-2.0
package com.talkbackvoiceclone.tts

import android.content.Context
import com.talkbackvoiceclone.tts.audio8.Audio8Engine
import com.talkbackvoiceclone.tts.audio8.Npy
import com.talkbackvoiceclone.tts.audio8.Wav
import com.talkbackvoiceclone.tts.model.ModelDownloader
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.Locale

/**
 * Reads and writes voice profiles.
 *
 * User recordings live in app-private storage (filesDir/audio8/voices/my_voice) as
 * reference.wav + meta.json + optional Audio8 codes.npy + optional MOSS moss_codes.json.
 * The small bundled Audio8 reference voices stay in assets; the large model graphs are
 * downloaded separately into filesDir/models/<id>/.
 */
object VoiceProfileStore {
    const val MY_VOICE_ID = "my_voice"
    const val MY_VOICE_NAME = "Mi Voz Clonada"
    const val MY_VOICE_NAME_MOSS = "Mi Voz Clonada (MOSS)"
    const val MOSS_BUILTIN_ID = "moss_builtin"
    const val MOSS_BUILTIN_NAME = "MOSS (built-in)"
    const val BUNDLED_EN_ID = "en_librispeech_1272"
    const val BUNDLED_JA_ID = "ja_funasr_example"
    const val BUNDLED_EN_NAME = "English · LibriSpeech 1272"
    const val BUNDLED_JA_NAME = "日本語 · Fun-ASR"

    val BUNDLED_IDS = listOf(BUNDLED_EN_ID, BUNDLED_JA_ID)
    private const val ASSET_VOICES = "audio8/voices"

    fun voicesDir(context: Context): File =
        File(File(context.filesDir, "audio8"), "voices").apply { mkdirs() }

    fun userVoiceDir(context: Context): File = File(voicesDir(context), MY_VOICE_ID)

    /** A user voice exists when its reference recording and transcript are present. */
    fun hasUserVoice(context: Context): Boolean {
        val dir = userVoiceDir(context)
        return File(dir, "meta.json").isFile && File(dir, "reference.wav").isFile
    }

    fun userReferenceFile(context: Context): File? =
        File(userVoiceDir(context), "reference.wav").takeIf { it.isFile }

    fun displayNameFor(context: Context, backend: TtsBackend): String =
        if (backend == TtsBackend.MOSS_TTS_NANO) MY_VOICE_NAME_MOSS else MY_VOICE_NAME

    fun bundledAvailable(context: Context): List<String> {
        val names = context.assets.list(ASSET_VOICES)?.toSet().orEmpty()
        return BUNDLED_IDS.filter { it in names }
    }

    fun available(context: Context, backend: TtsBackend): List<VoiceProfile> {
        val out = ArrayList<VoiceProfile>()
        if (hasUserVoice(context)) runCatching { loadUser(context, backend) }.onSuccess(out::add)
        if (backend == TtsBackend.MOSS_TTS_NANO) {
            out.add(mossBuiltinProfile())
        } else {
            for (id in bundledAvailable(context)) {
                runCatching { loadBundled(context, id) }.onSuccess(out::add)
            }
        }
        return out
    }

    fun resolve(context: Context, voiceName: String?, backend: TtsBackend): VoiceProfile? {
        if (voiceName.isNullOrBlank()) return null
        val wanted = voiceName.lowercase(Locale.ROOT)
        if (hasUserVoice(context) && (wanted == MY_VOICE_ID || wanted == MY_VOICE_NAME.lowercase(Locale.ROOT) ||
                wanted == MY_VOICE_NAME_MOSS.lowercase(Locale.ROOT))) {
            return loadUser(context, backend)
        }
        if (backend == TtsBackend.MOSS_TTS_NANO &&
            (wanted == MOSS_BUILTIN_ID || wanted == MOSS_BUILTIN_NAME.lowercase(Locale.ROOT))) {
            return mossBuiltinProfile()
        }
        return available(context, backend).firstOrNull {
            it.id.lowercase(Locale.ROOT) == wanted || it.displayName.lowercase(Locale.ROOT) == wanted
        }
    }

    fun defaultProfile(context: Context, backend: TtsBackend): VoiceProfile? {
        if (hasUserVoice(context)) {
            runCatching { loadUser(context, backend) }.onSuccess { return it }
        }
        if (backend == TtsBackend.MOSS_TTS_NANO) return mossBuiltinProfile()
        for (id in BUNDLED_IDS) {
            if (id in bundledAvailable(context)) {
                runCatching { loadBundled(context, id) }.onSuccess { return it }
            }
        }
        return null
    }

    fun load(context: Context, id: String, backend: TtsBackend): VoiceProfile? = when (id) {
        MY_VOICE_ID -> if (hasUserVoice(context)) loadUser(context, backend) else null
        MOSS_BUILTIN_ID -> if (backend == TtsBackend.MOSS_TTS_NANO) mossBuiltinProfile() else null
        BUNDLED_EN_ID, BUNDLED_JA_ID -> if (id in bundledAvailable(context)) loadBundled(context, id) else null
        else -> null
    }

    fun mossBuiltinProfile(): VoiceProfile = VoiceProfile(
        id = MOSS_BUILTIN_ID,
        displayName = MOSS_BUILTIN_NAME,
        transcript = "",
        codes = null,
        locale = Locale.US,
        referenceAudioPath = null,
        bundled = true,
        mossBuiltin = true,
    )

    private fun loadUser(context: Context, backend: TtsBackend): VoiceProfile {
        val dir = userVoiceDir(context)
        val meta = JSONObject(File(dir, "meta.json").readText())
        val transcript = meta.getString("reference_text")
        val tag = meta.optString("locale", "")
        val locale = if (tag.isBlank()) Locale.getDefault() else Locale.forLanguageTag(tag)
        val codesFile = File(dir, "codes.npy")
        val codes = if (codesFile.isFile) {
            readCodes(codesFile.readBytes(), codesFile.path)
        } else {
            null
        }
        val ref = File(dir, "reference.wav")
        return VoiceProfile(
            id = MY_VOICE_ID,
            displayName = displayNameFor(context, backend),
            transcript = transcript,
            codes = codes,
            locale = locale,
            referenceAudioPath = if (ref.isFile) ref.path else null,
            bundled = false,
        )
    }

    private fun loadBundled(context: Context, id: String): VoiceProfile {
        val meta = JSONObject(context.assets.open(ASSET_VOICES + "/" + id + "/meta.json").use {
            it.bufferedReader().readText()
        })
        val codes = readCodes(
            context.assets.open(ASSET_VOICES + "/" + id + "/codes.npy").use { it.readBytes() },
            "assets/" + ASSET_VOICES + "/" + id + "/codes.npy",
        )
        val display = when (id) {
            BUNDLED_EN_ID -> BUNDLED_EN_NAME
            BUNDLED_JA_ID -> BUNDLED_JA_NAME
            else -> id
        }
        val locale = when (id) {
            BUNDLED_JA_ID -> Locale.JAPAN
            else -> Locale.US
        }
        return VoiceProfile(
            id = id,
            displayName = display,
            transcript = meta.getString("reference_text"),
            codes = codes,
            locale = locale,
            referenceAudioPath = null,
            bundled = true,
        )
    }

    private fun readCodes(bytes: ByteArray, name: String): Array<IntArray> {
        val npy = Npy.loadInts(bytes, name)
        require(npy.shape.size == 2 && npy.shape[0] == Audio8Engine.NUM_CB) {
            name + ": codes shape " + npy.shape.toList()
        }
        val n = npy.shape[1]
        require(n in 1..Audio8Engine.ENC_FRAMES) { name + ": " + n + " frames" }
        return Array(Audio8Engine.NUM_CB) { q -> IntArray(n) { npy.data[q * n + it] } }
    }

    /**
     * Saves [audio] (44.1 kHz mono float, already trimmed and normalized) and the voice
     * transcript as my_voice. [codes] are optional Audio8 codes; when the Audio8 model is
     * not downloaded only the WAV and meta are stored and MOSS can still clone the voice.
     */
    fun saveUserVoice(
        context: Context,
        codes: Array<IntArray>?,
        transcript: String,
        audio: FloatArray,
        sampleRate: Int = Audio8Engine.SR,
        locale: Locale,
        guideText: String,
    ): VoiceProfile {
        val refText = transcript.trim()
        require(refText.isNotBlank()) {
            "La transcripción de la referencia (ref_text) es obligatoria para clonar la voz."
        }
        val validation = ReferenceRules.validate(audio.size, sampleRate)
        require(validation.ok) { validation.message ?: "La referencia debe durar entre 10 y 30 s." }
        if (codes != null) {
            require(codes.size == Audio8Engine.NUM_CB) { "expected " + Audio8Engine.NUM_CB + " codebook rows" }
            val n = codes[0].size
            require(n in 1..Audio8Engine.ENC_FRAMES) { "invalid voice length: " + n }
        }
        val voices = voicesDir(context)
        val tmp = File(voices, "." + MY_VOICE_ID + ".tmp")
        tmp.deleteRecursively()
        check(tmp.mkdirs()) { "could not create " + tmp.path }
        try {
            if (codes != null) {
                val n = codes[0].size
                Npy.saveU2(
                    File(tmp, "codes.npy"),
                    intArrayOf(Audio8Engine.NUM_CB, n),
                    IntArray(Audio8Engine.NUM_CB * n) { codes[it / n][it % n] },
                )
            }
            val meta = JSONObject()
                .put("reference_text", refText)
                .put("ref_text", refText)
                .put("locale", locale.toLanguageTag())
                .put("guide_text", guideText)
                .put("sample_rate", sampleRate)
                .put("duration_seconds", audio.size.toDouble() / sampleRate)
                .put("source", "recorded or imported on this phone by TalkBack VoiceClone TTS")
                .put("created_epoch_ms", System.currentTimeMillis())
            if (codes != null) {
                meta.put("audio8_codes", true)
                meta.put("shape", JSONArray(listOf(Audio8Engine.NUM_CB, codes[0].size)))
                meta.put("encoder", Audio8Engine.ENCODER)
            }
            File(tmp, "meta.json").writeText(meta.toString(2))
            Wav.writeMono16(File(tmp, "reference.wav"), Wav.floatToPcm16(audio), sampleRate)
            val dest = userVoiceDir(context)
            dest.deleteRecursively()
            check(tmp.renameTo(dest)) { "could not write " + dest.path }
        } finally {
            if (tmp.exists()) tmp.deleteRecursively()
        }
        return loadUser(context, TtsBackend.MOSS_TTS_NANO)
    }

    // ---------------- MOSS code cache ----------------

    private fun mossCodesFile(context: Context): File = File(userVoiceDir(context), "moss_codes.json")

    /** Cached MOSS codec frames for the current reference WAV, or null when absent/stale. */
    fun loadMossCodes(context: Context, referenceSha256: String): List<IntArray>? {
        val file = mossCodesFile(context)
        if (!file.isFile) return null
        return runCatching {
            val o = JSONObject(file.readText())
            // Version 2 = 10 s windows with 2 s overlap; older caches used a different
            // codec-encode path and must be regenerated.
            if (o.optInt("version", 0) < MOSS_CODES_VERSION) return null
            if (o.optString("reference_sha256") != referenceSha256) return null
            val rows = o.getJSONArray("codes")
            List(rows.length()) { f ->
                val row = rows.getJSONArray(f)
                IntArray(row.length()) { q -> row.getInt(q) }
            }
        }.getOrNull()
    }

    fun saveMossCodes(context: Context, referenceSha256: String, frames: List<IntArray>, transcript: String) {
        if (frames.isEmpty()) return
        val dir = userVoiceDir(context)
        val tmp = File(dir, "moss_codes.json.tmp")
        val codes = JSONArray()
        for (frame in frames) {
            val row = JSONArray()
            for (v in frame) row.put(v)
            codes.put(row)
        }
        val o = JSONObject()
            .put("version", MOSS_CODES_VERSION)
            .put("reference_sha256", referenceSha256)
            .put("frames", frames.size)
            .put("quantizers", frames[0].size)
            .put("transcript", transcript)
            .put("codes", codes)
        tmp.writeText(o.toString())
        val target = mossCodesFile(context)
        if (target.exists()) target.delete()
        check(tmp.renameTo(target)) { "could not save MOSS code cache" }
    }

    fun referenceSha256(reference: File): String = ModelDownloader.sha256(reference)

    fun deleteUserVoice(context: Context) {
        userVoiceDir(context).deleteRecursively()
    }

    /** Bump when the reference codec-encode path changes so old caches are discarded. */
    private const val MOSS_CODES_VERSION = 2
}
