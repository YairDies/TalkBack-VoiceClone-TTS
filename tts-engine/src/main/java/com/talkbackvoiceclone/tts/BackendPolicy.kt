// SPDX-License-Identifier: Apache-2.0
package com.talkbackvoiceclone.tts

import android.content.Context
import android.os.Build
import android.util.Log
import com.talkbackvoiceclone.tts.model.ModelCatalog

enum class TtsBackend(val modelId: String, val displayName: String) {
    MOSS_TTS_NANO(ModelCatalog.MOSS_ID, "MOSS-TTS-Nano INT8"),
    AUDIO8_TTS(ModelCatalog.AUDIO8_ID, "Audio8-TTS-Realistic"),
}

/**
 * Chooses which on-device backend the TTS service should use.
 *
 * - Snapdragon 870-class and other CPU-only devices default to MOSS-TTS-Nano INT8.
 * - Snapdragon 8 Gen 3/4/5 class devices prefer Audio8-TTS when its model is downloaded,
 *   because its 44.1 kHz codec is too heavy for an old CPU.
 * - If the preferred model is missing, the other downloaded backend is used; if neither
 *   is downloaded, the preferred backend is reported so the UI can point at the model
 *   manager.
 *
 * The Audio8 codec policy is kept here as well: the AR graphs always run on CPU with 4
 * threads; the fp16 codec may use the OpenCL GPU only after its output check passes.
 * NPU execution would need AOT-compiled graphs, which neither model ships; capability is
 * detected and logged, never faked.
 */
data class BackendPolicy(
    val selectedBackend: TtsBackend,
    val preferredBackend: TtsBackend,
    val backendReason: String,
    val arBackend: String,
    val codecMode: String,
    val threads: Int,
    /** ONNX Runtime intra-op threads for MOSS. The 8-core Snapdragon 870 benefits from 6. */
    val mossThreads: Int,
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
        private const val TAG = "BackendPolicy"
        private val npuAotSocs = listOf("SM8850", "SM8750", "SM8650", "TENSOR G6", "TENSOR G5")
        private val audio8Socs = listOf("SM8650", "SM8750", "SM8850", "SM8845", "SM8735")

        /** Hardware-only decision; no model files are inspected. */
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
            val chipUpper = (socModel + " " + hardware + " " + board).uppercase()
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
            val npuCompatible = qualcomm && npuAotSocs.any { chipUpper.contains(it, true) }
            val npuDetail = if (npuCompatible) {
                "NPU-capable SoC detected, but no precompiled NPU graphs are bundled; using CPU"
            } else {
                "no NPU-compiled graphs for this SoC; using CPU"
            }
            val cores = Runtime.getRuntime().availableProcessors()
            val threads = cores.coerceIn(2, 4)
            val mossThreads = cores.coerceIn(2, 4)
            val codecMode = if (gpuExpected) "auto" else "cpu"
            val prefersAudio8 = audio8Socs.any { chipUpper.contains(it, true) } ||
                board.contains("pineapple", true)
            val preferred = if (prefersAudio8) TtsBackend.AUDIO8_TTS else TtsBackend.MOSS_TTS_NANO
            val summary = "soc=" + manufacturer.ifBlank { "unknown" } + "/" + chip +
                " hw=" + hardware.ifBlank { "unknown" } + " ar=CPU" + " threads=" + threads +
                " moss_threads=" + mossThreads + " codec=" + codecMode + " preferred=" + preferred.displayName +
                " npu=" + npuDetail
            return BackendPolicy(
                selectedBackend = preferred,
                preferredBackend = preferred,
                backendReason = "hardware default",
                arBackend = "CPU",
                codecMode = codecMode,
                threads = threads,
                mossThreads = mossThreads,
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

        /** Hardware decision plus downloaded-model availability and fallback. */
        fun resolve(context: Context): BackendPolicy {
            val base = detect()
            val mossReady = ModelCatalog.isDownloaded(context, ModelCatalog.MOSS_ID)
            val audio8Ready = ModelCatalog.isDownloaded(context, ModelCatalog.AUDIO8_ID)
            val selected: TtsBackend
            val reason: String
            when {
                base.preferredBackend == TtsBackend.AUDIO8_TTS && audio8Ready -> {
                    selected = TtsBackend.AUDIO8_TTS
                    reason = "high-end SoC and Audio8 model downloaded"
                }
                mossReady -> {
                    selected = TtsBackend.MOSS_TTS_NANO
                    reason = if (base.preferredBackend == TtsBackend.MOSS_TTS_NANO) {
                        "default for CPU-class SoC and MOSS model downloaded"
                    } else {
                        "Audio8 model missing; falling back to downloaded MOSS"
                    }
                }
                audio8Ready -> {
                    selected = TtsBackend.AUDIO8_TTS
                    reason = "MOSS model missing; using downloaded Audio8"
                }
                else -> {
                    selected = base.preferredBackend
                    reason = "no model downloaded; preferred backend selected"
                }
            }
            val chip = listOf(base.socModel, base.hardware).firstOrNull { it.isNotBlank() } ?: "unknown"
            Log.i(TAG, "selected " + selected.displayName + " for " + chip + " reason=" + reason +
                " moss_ready=" + mossReady + " audio8_ready=" + audio8Ready)
            return base.copy(
                selectedBackend = selected,
                backendReason = reason,
                summary = base.summary + " selected=" + selected.displayName +
                    " moss_ready=" + mossReady + " audio8_ready=" + audio8Ready,
            )
        }
    }
}
