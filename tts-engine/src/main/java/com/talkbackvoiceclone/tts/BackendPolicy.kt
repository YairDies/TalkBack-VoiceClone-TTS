// SPDX-License-Identifier: Apache-2.0
package com.talkbackvoiceclone.tts

import android.os.Build
import java.util.Locale

/**
 * Chooses the LiteRT backends that the shipped Audio8-TTS graphs are qualified for.
 *
 * - The two autoregressive graphs hold int8 weights and are qualified on CPU (XNNPACK, 4 threads)
 *   by the model publisher. The GPU variants measured by the publisher are not shipped.
 * - The codec decoder has rewritten fp16 graphs. "auto" lets LiteRT try the GPU (OpenCL) and
 *   verifies its output against the CPU reference shipped in the APK; if the check fails the
 *   decoder falls back to CPU automatically inside Audio8Engine.
 * - NPU: LiteRT NPU execution needs graphs compiled ahead of time for a specific SoC. No such
 *   graphs are distributed with this project, so the policy reports NPU capability in the log
 *   and deliberately stays on CPU/GPU instead of pretending an unsupported delegate works.
 */
data class BackendPolicy(
    val arBackend: String,
    val codecMode: String,
    val threads: Int,
    val socManufacturer: String,
    val socModel: String,
    val hardware: String,
    val gpuExpected: Boolean,
    val npuCompatible: Boolean,
    val npuActive: Boolean,
    val npuDetail: String,
    val summary: String,
) {
    companion object {
        private val npuAotSocs = listOf("SM8850", "SM8750", "SM8650", "TENSOR G6", "TENSOR G5")

        fun detect(): BackendPolicy {
            val manufacturer = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                Build.SOC_MANUFACTURER.orEmpty()
            } else {
                ""
            }
            val socModel = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                Build.SOC_MODEL.orEmpty()
            } else {
                ""
            }
            val hardware = Build.HARDWARE.orEmpty()
            val board = Build.BOARD.orEmpty()
            val chip = listOf(socModel, hardware, board).firstOrNull { it.isNotBlank() } ?: "unknown"
            val qualcomm = manufacturer.contains("qti", true) ||
                manufacturer.contains("qualcomm", true) ||
                hardware.startsWith("qcom", true) ||
                board.contains("kona", true) || board.contains("taro", true) ||
                board.contains("lahaina", true) || board.contains("kalama", true) ||
                board.contains("pineapple", true) || board.contains("sun", true)
            val gpuExpected = qualcomm ||
                hardware.contains("mt", true) || hardware.contains("exynos", true) ||
                hardware.contains("tensor", true) || manufacturer.contains("mediatek", true) ||
                manufacturer.contains("samsung", true) || manufacturer.contains("google", true)
            val npuCompatible = qualcomm && npuAotSocs.any { chip.contains(it, true) || board.contains(it, true) }
            val npuDetail = if (npuCompatible) {
                "NPU-capable SoC detected, but no precompiled NPU graphs are bundled; using CPU AR + GPU/CPU codec"
            } else {
                "no NPU-compiled Audio8 graphs for this SoC; CPU AR + GPU/CPU codec"
            }
            val threads = Runtime.getRuntime().availableProcessors().coerceIn(2, 4)
            // Measured on this project: on a Snapdragon 870 (SM8250/Adreno 650) the GPU
            // codec is still ~3x faster per call than the CPU codec, although that older
            // GPU is too slow for real-time synthesis. Keep the verified GPU path; the
            // in-engine output check falls back to CPU whenever a GPU is not usable.
            val codecMode = if (gpuExpected) "auto" else "cpu"
            val summary = "soc=" + manufacturer.ifBlank { "unknown" } + "/" + chip +
                " hw=" + hardware.ifBlank { "unknown" } + " ar=" + "CPU" + " threads=" + threads +
                " codec=" + codecMode + " npu=" + npuDetail
            return BackendPolicy(
                arBackend = "CPU",
                codecMode = codecMode,
                threads = threads,
                socManufacturer = manufacturer,
                socModel = socModel,
                hardware = hardware,
                gpuExpected = gpuExpected,
                npuCompatible = npuCompatible,
                npuActive = false,
                npuDetail = npuDetail,
                summary = summary,
            )
        }
    }
}
