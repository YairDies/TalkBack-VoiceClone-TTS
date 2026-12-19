// SPDX-License-Identifier: Apache-2.0
package com.talkbackvoiceclone.tts

/** Validation shared by recording, file import, registration and the MOSS encoder. */
object ReferenceRules {
    const val MIN_SECONDS = 10.0
    const val MAX_SECONDS = 30.0
    const val RECOMMENDED_SECONDS = 15.0

    data class Result(val ok: Boolean, val durationSeconds: Double, val message: String?)

    fun durationSeconds(samples: Int, sampleRate: Int): Double =
        if (sampleRate <= 0) 0.0 else samples.toDouble() / sampleRate.toDouble()

    fun validateDuration(durationSeconds: Double): Result = when {
        !durationSeconds.isFinite() || durationSeconds <= 0.0 -> Result(false, durationSeconds, "La referencia no contiene audio válido.")
        durationSeconds < MIN_SECONDS -> Result(
            false,
            durationSeconds,
            "La referencia es demasiado corta (" + "%.1f".format(durationSeconds) + " s); se recomienda al menos 10 s para una clonación estable.",
        )
        durationSeconds > MAX_SECONDS -> Result(
            false,
            durationSeconds,
            "La referencia es demasiado larga (" + "%.1f".format(durationSeconds) + " s); el máximo es 30 s.",
        )
        else -> Result(true, durationSeconds, null)
    }

    fun validate(samples: Int, sampleRate: Int): Result =
        validateDuration(durationSeconds(samples, sampleRate))
}
