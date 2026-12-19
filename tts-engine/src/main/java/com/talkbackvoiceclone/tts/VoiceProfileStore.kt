// SPDX-License-Identifier: Apache-2.0
package com.talkbackvoiceclone.tts

import android.content.Context
import com.talkbackvoiceclone.tts.audio8.Audio8Engine
import com.talkbackvoiceclone.tts.audio8.Npy
import com.talkbackvoiceclone.tts.audio8.Wav
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.Locale

/**
 * Reads and writes voice profiles.
 *
 * User recordings live in app-private storage (filesDir/audio8/voices/my_voice) so the TTS
 * service can use them without external-storage permissions. The two small bundled reference
 * voices stay in assets and are read directly; the large model graphs are never stored here.
 */
object VoiceProfileStore {
    const val MY_VOICE_ID = "my_voice"
    const val MY_VOICE_NAME = "Mi Voz Clonada"
    const val BUNDLED_EN_ID = "en_librispeech_1272"
    const val BUNDLED_JA_ID = "ja_funasr_example"
    const val BUNDLED_EN_NAME = "English · LibriSpeech 1272"
    const val BUNDLED_JA_NAME = "日本語 · Fun-ASR"

    val BUNDLED_IDS = listOf(BUNDLED_EN_ID, BUNDLED_JA_ID)
    private const val ASSET_VOICES = "audio8/voices"

    fun voicesDir(context: Context): File =
        File(File(context.filesDir, "audio8"), "voices").apply { mkdirs() }

    fun userVoiceDir(context: Context): File = File(voicesDir(context), MY_VOICE_ID)

    fun hasUserVoice(context: Context): Boolean {
        val dir = userVoiceDir(context)
        return File(dir, "meta.json").isFile && File(dir, "codes.npy").isFile
    }

    fun bundledAvailable(context: Context): List<String> {
        val names = context.assets.list(ASSET_VOICES)?.toSet().orEmpty()
        return BUNDLED_IDS.filter { it in names }
    }

    fun available(context: Context): List<VoiceProfile> {
        val out = ArrayList<VoiceProfile>()
        if (hasUserVoice(context)) out.add(loadUser(context))
        for (id in bundledAvailable(context)) {
            runCatching { loadBundled(context, id) }.onSuccess(out::add)
        }
        return out
    }

    fun resolve(context: Context, voiceName: String?): VoiceProfile? {
        if (voiceName.isNullOrBlank()) return null
        val wanted = voiceName.lowercase(Locale.ROOT)
        return available(context).firstOrNull {
            it.id.lowercase(Locale.ROOT) == wanted || it.displayName.lowercase(Locale.ROOT) == wanted
        }
    }

    fun defaultProfile(context: Context): VoiceProfile? {
        if (hasUserVoice(context)) {
            runCatching { loadUser(context) }.onSuccess { return it }
        }
        for (id in BUNDLED_IDS) {
            if (id in bundledAvailable(context)) {
                runCatching { loadBundled(context, id) }.onSuccess { return it }
            }
        }
        return null
    }

    fun load(context: Context, id: String): VoiceProfile? = when (id) {
        MY_VOICE_ID -> if (hasUserVoice(context)) loadUser(context) else null
        BUNDLED_EN_ID, BUNDLED_JA_ID -> if (id in bundledAvailable(context)) loadBundled(context, id) else null
        else -> null
    }

    private fun loadUser(context: Context): VoiceProfile {
        val dir = userVoiceDir(context)
        val meta = JSONObject(File(dir, "meta.json").readText())
        val transcript = meta.getString("reference_text")
        val tag = meta.optString("locale", "")
        val locale = if (tag.isBlank()) Locale.getDefault() else Locale.forLanguageTag(tag)
        val codes = readCodes(File(dir, "codes.npy").readBytes(), File(dir, "codes.npy").path)
        val ref = File(dir, "reference.wav")
        return VoiceProfile(
            id = MY_VOICE_ID,
            displayName = MY_VOICE_NAME,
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
     * Saves [audio] (44.1 kHz mono float, already trimmed and normalized) and its codes as
     * my_voice. The transcript is the sentence the user read; it must match the recording exactly.
     */
    fun saveUserVoice(
        context: Context,
        codes: Array<IntArray>,
        transcript: String,
        audio: FloatArray,
        locale: Locale,
        guideText: String,
    ): VoiceProfile {
        require(codes.size == Audio8Engine.NUM_CB) { "expected " + Audio8Engine.NUM_CB + " codebook rows" }
        val n = codes[0].size
        require(n in 1..Audio8Engine.ENC_FRAMES) { "invalid voice length: " + n }
        val voices = voicesDir(context)
        val tmp = File(voices, "." + MY_VOICE_ID + ".tmp")
        tmp.deleteRecursively()
        check(tmp.mkdirs()) { "could not create " + tmp.path }
        try {
            Npy.saveU2(
                File(tmp, "codes.npy"),
                intArrayOf(Audio8Engine.NUM_CB, n),
                IntArray(Audio8Engine.NUM_CB * n) { codes[it / n][it % n] },
            )
            val meta = JSONObject()
                .put("reference_text", transcript)
                .put("locale", locale.toLanguageTag())
                .put("guide_text", guideText)
                .put("shape", JSONArray(listOf(Audio8Engine.NUM_CB, n)))
                .put("sample_rate", Audio8Engine.SR)
                .put("source", "recorded on this phone by TalkBack VoiceClone TTS")
                .put("encoder", Audio8Engine.ENCODER)
                .put("created_epoch_ms", System.currentTimeMillis())
            File(tmp, "meta.json").writeText(meta.toString(2))
            Wav.writeMono16(File(tmp, "reference.wav"), Wav.floatToPcm16(audio), Audio8Engine.SR)
            val dest = userVoiceDir(context)
            dest.deleteRecursively()
            check(tmp.renameTo(dest)) { "could not write " + dest.path }
        } finally {
            if (tmp.exists()) tmp.deleteRecursively()
        }
        return loadUser(context)
    }

    fun deleteUserVoice(context: Context) {
        userVoiceDir(context).deleteRecursively()
    }
}
