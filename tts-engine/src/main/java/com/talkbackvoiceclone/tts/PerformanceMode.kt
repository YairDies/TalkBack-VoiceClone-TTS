// SPDX-License-Identifier: Apache-2.0
package com.talkbackvoiceclone.tts

import android.content.Context

/**
 * User-selected memory/speed profile for MOSS-TTS-Nano.
 *
 * false (default): all graphs run with ONNX Runtime NO_OPT. PSS stays under ~520 MB on
 * a 6 GB Snapdragon 870, but RTF on that phone is roughly 1.1-1.4.
 * true: decode_step and the local sampler are optimized by ONNX Runtime. This fuses
 * kernels and reaches RTF ~0.9, at the cost of duplicating INT8 weights in the native
 * heap (PSS ~850-940 MB). The TTS service reads this value when it loads the model.
 */
object PerformanceMode {
    private const val PREFS = "voiceclone_performance"
    private const val KEY = "moss_high_performance"

    fun isEnabled(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY, false)

    fun setEnabled(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY, enabled).apply()
    }
}
