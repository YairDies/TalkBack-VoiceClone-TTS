// SPDX-License-Identifier: Apache-2.0
package com.talkbackvoiceclone.tts.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ModelCatalogTest {
    @Test
    fun catalogHasExpectedModelsAndSizes() {
        assertEquals(2, ModelCatalog.all.size)
        assertEquals(ModelCatalog.MOSS_ID, ModelCatalog.MOSS.id)
        assertEquals(ModelCatalog.AUDIO8_ID, ModelCatalog.AUDIO8.id)
        assertEquals(13, ModelCatalog.MOSS.files.size)
        assertEquals(288_067_050L, ModelCatalog.MOSS.totalBytes)
        assertEquals(6, ModelCatalog.AUDIO8.files.size)
        assertEquals(1_581_034_080L, ModelCatalog.AUDIO8.totalBytes)
    }

    @Test
    fun everyFileHasAnHttpsUrlAndSha256() {
        val hex = Regex("^[0-9a-f]{64}$")
        val names = HashSet<String>()
        for (model in ModelCatalog.all) {
            for (file in model.files) {
                assertTrue(file.url, file.url.startsWith("https://"))
                assertTrue(file.name + " hash", hex.matches(file.sha256))
                assertTrue(file.name + " size", file.bytes > 0)
                assertTrue("duplicate file " + file.name, names.add(model.id + "/" + file.name))
            }
        }
    }

    @Test
    fun fileNamesMatchTheEngineExpectations() {
        val moss = ModelCatalog.MOSS.files.map { it.name }.toSet()
        for (name in listOf(
            "moss_tts_prefill.onnx",
            "moss_tts_decode_step.onnx",
            "moss_tts_local_fixed_sampled_frame.onnx",
            "moss_tts_global_shared_int8.data",
            "moss_tts_local_fixed_sampled_frame_int8.data",
            "tokenizer.model",
            "browser_poc_manifest.json",
            "tts_browser_onnx_meta.json",
            "moss_audio_tokenizer_encode.onnx",
            "moss_audio_tokenizer_decode_step.onnx",
            "codec_browser_onnx_meta.json",
        )) {
            assertTrue("missing " + name, name in moss)
        }
    }
}
