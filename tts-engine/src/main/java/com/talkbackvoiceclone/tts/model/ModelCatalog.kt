// SPDX-License-Identifier: Apache-2.0
package com.talkbackvoiceclone.tts.model

import android.content.Context
import com.talkbackvoiceclone.tts.model.ModelCatalog.AUDIO8_ID
import com.talkbackvoiceclone.tts.model.ModelCatalog.MOSS_ID
import java.io.File

/**
 * Downloadable TTS backends. The APK ships no model weights: every entry here is fetched
 * on demand by the configuration app into filesDir/models/<id>/.
 *
 * Sizes and SHA-256 values were taken from the model repositories' file listings and
 * verified against the downloaded files. They are checked after every download.
 */
object ModelCatalog {
    const val MOSS_ID = "moss-tts-nano-int8"
    const val AUDIO8_ID = "audio8-tts-realistic"

    data class ModelFile(
        val name: String,
        val url: String,
        val bytes: Long,
        val sha256: String,
    )

    data class ModelInfo(
        val id: String,
        val title: String,
        val description: String,
        val recommendedFor: String,
        val files: List<ModelFile>,
    ) {
        val totalBytes: Long get() = files.sumOf { it.bytes }
        val totalMb: Long get() = totalBytes / (1024L * 1024L)
    }

    private const val MOSS_BASE = "https://huggingface.co/REALBITS/MOSS-TTS-Nano-100M-ONNX-int8/resolve/main/"
    private const val CODEC_BASE = "https://huggingface.co/OpenMOSS-Team/MOSS-Audio-Tokenizer-Nano-ONNX/resolve/main/"
    private const val AUDIO8_BASE = "https://huggingface.co/litert-community/Audio8-TTS-Realistic-0.6b/resolve/main/"

    val MOSS = ModelInfo(
        id = MOSS_ID,
        title = "MOSS-TTS-Nano INT8",
        description = "100M-parameter multilingual TTS with zero-shot voice cloning, ONNX Runtime Mobile, " +
            "shared INT8 weights and a frame-by-frame streaming codec. Recommended for Snapdragon 870-class CPUs.",
        recommendedFor = "Snapdragon 870 and other CPU-only devices",
        files = listOf(
            ModelFile("moss_tts_prefill.onnx", MOSS_BASE + "moss_tts_prefill.onnx", 477_742,
                "25409338ab270f9cad4faea12e5ae9ee29dbc3cacb8ee9eafbc16fc85706b095"),
            ModelFile("moss_tts_decode_step.onnx", MOSS_BASE + "moss_tts_decode_step.onnx", 489_413,
                "854d6d905f230e58b03fd12ca9a930d852086db231d10c00d21fb66f8a567aee"),
            ModelFile("moss_tts_local_fixed_sampled_frame.onnx", MOSS_BASE + "moss_tts_local_fixed_sampled_frame.onnx",
                744_178, "3baf66aac8bb52e4d7adc9204299a4947788b100efdd07af198f117a59f120a6"),
            ModelFile("moss_tts_global_shared_int8.data", MOSS_BASE + "moss_tts_global_shared_int8.data", 110_512_128,
                "b127207a2274826b113fd3f2c4917ef366535c3324dd0f8fe95d6355626a85bb"),
            ModelFile("moss_tts_local_fixed_sampled_frame_int8.data",
                MOSS_BASE + "moss_tts_local_fixed_sampled_frame_int8.data", 84_974_592,
                "dbbdde4c10bf59e7d63087c6688ca18bad46088d5e4c8c0b7d9e858304d44aa4"),
            ModelFile("tokenizer.model", MOSS_BASE + "tokenizer.model", 470_897,
                "c353ee1479b536bf414c1b247f5542b6607fb8ae91320e5af1781fee200fddff"),
            ModelFile("browser_poc_manifest.json", MOSS_BASE + "browser_poc_manifest.json", 503_354,
                "097d80e993dc29f0bae427590b4f77084a161cb578b50d82c29f455d5faa9eee"),
            ModelFile("tts_browser_onnx_meta.json", MOSS_BASE + "tts_browser_onnx_meta.json", 4_487,
                "3edf25232dcd0af3d061c837e9a968a39e2f8592e06777d740503c4f2244f95c"),
            ModelFile("moss_audio_tokenizer_encode.onnx", CODEC_BASE + "moss_audio_tokenizer_encode.onnx", 815_775,
                "eadea4a645abdcf98714c7aead122ee2ce7da6e080f9f80b977cd1ca8e19473a"),
            ModelFile("moss_audio_tokenizer_encode.data", CODEC_BASE + "moss_audio_tokenizer_encode.data", 44_507_136,
                "aa751265b2bab2887eac224484546b194875aa7494b607115439b3dc6b228a2c"),
            ModelFile("moss_audio_tokenizer_decode_step.onnx", CODEC_BASE + "moss_audio_tokenizer_decode_step.onnx",
                351_400, "9527c86a29e1837edec1f74db57d5eeaadb3a715af3382703566460afed25855"),
            ModelFile("moss_audio_tokenizer_decode_shared.data", CODEC_BASE + "moss_audio_tokenizer_decode_shared.data",
                44_198_912, "e69d52e0f4e84ca27850557ee54face46632d3a5a16c89bd246c7c408466dcad"),
            ModelFile("codec_browser_onnx_meta.json", CODEC_BASE + "codec_browser_onnx_meta.json", 17_036,
                "3e291c883bb7d11ff2fe8e964e3e495519760358859f35c951254c7741592731"),
        ),
    )

    val AUDIO8 = ModelInfo(
        id = AUDIO8_ID,
        title = "Audio8-TTS-Realistic 0.6B",
        description = "Higher-quality 44.1 kHz voice cloning on LiteRT. Needs a recent flagship SoC to stay " +
            "near real time; on a Snapdragon 870 it is several times slower than real time.",
        recommendedFor = "Snapdragon 8 Gen 3/4/5 class devices",
        files = listOf(
            ModelFile("slow_ar_int8.tflite", AUDIO8_BASE + "slow_ar_int8.tflite", 558_303_696,
                "8a54c2a1d331e0bb9efa42c98506672ab7739a1d9a77cf54f7d383c8903d882e"),
            ModelFile("fast_ar_int8.tflite", AUDIO8_BASE + "fast_ar_int8.tflite", 67_780_320,
                "0a0bc9f0a969c09f9b2af69231a677db3cb93852b2b8a04609413096b5e48ac0"),
            ModelFile("codec_decoder_fp16_T128.tflite", AUDIO8_BASE + "codec_decoder_fp16_T128.tflite", 261_633_152,
                "e1f187dcf29d3caef749af2aaca68039020220c6cb491c2a780faba62f232a79"),
            ModelFile("codec_decoder_fp16_T192.tflite", AUDIO8_BASE + "codec_decoder_fp16_T192.tflite", 261_829_760,
                "21c04bd04ed27c42ec6fc92cf26a854850fc7c8d746fb766cca04bc3640d1b68"),
            ModelFile("codec_encoder_fp16_10s.tflite", AUDIO8_BASE + "codec_encoder_fp16_10s.tflite", 419_269_280,
                "e27deb6663e25919d2149c63ff70e10418f0f341df963d2ae458d1466359a977"),
            ModelFile("tokenizer.json", AUDIO8_BASE + "tokenizer.json", 12_217_872,
                "f24e08099d45a8adf3f52f5f0b03276e433bb9d689bb15fcbcc48ce58744588b"),
        ),
    )

    val all: List<ModelInfo> = listOf(MOSS, AUDIO8)

    fun byId(id: String): ModelInfo? = all.firstOrNull { it.id == id }

    fun modelDir(context: Context, id: String): File = File(File(context.filesDir, "models"), id).apply { mkdirs() }

    fun file(context: Context, id: String, name: String): File = File(modelDir(context, id), name)

    fun missingFiles(context: Context, id: String): List<ModelFile> {
        val info = byId(id) ?: return emptyList()
        val dir = modelDir(context, id)
        return info.files.filter { f ->
            val target = File(dir, f.name)
            !target.isFile || target.length() != f.bytes
        }
    }

    fun isDownloaded(context: Context, id: String): Boolean {
        val info = byId(id) ?: return false
        return missingFiles(context, id).isEmpty() && info.files.isNotEmpty()
    }

    fun downloadedBytes(context: Context, id: String): Long {
        val info = byId(id) ?: return 0
        val dir = modelDir(context, id)
        return info.files.sumOf { f -> File(dir, f.name).let { if (it.isFile) minOf(it.length(), f.bytes) else 0L } }
    }

    fun delete(context: Context, id: String) {
        modelDir(context, id).deleteRecursively()
    }

    fun missingSummary(context: Context, id: String): String =
        missingFiles(context, id).joinToString(", ") { it.name }
}
