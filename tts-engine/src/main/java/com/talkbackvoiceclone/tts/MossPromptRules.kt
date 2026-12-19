// SPDX-License-Identifier: Apache-2.0
package com.talkbackvoiceclone.tts

/** Validation used by the MOSS engine before it starts a cloning synthesis. */
object MossPromptRules {
    fun requireReferenceText(promptCodes: List<IntArray>?, refText: String?) {
        val cloning = promptCodes != null && promptCodes.isNotEmpty()
        if (cloning && refText.isNullOrBlank()) {
            throw IllegalArgumentException(
                "La transcripción exacta de la referencia (ref_text) es obligatoria para clonar la voz.",
            )
        }
    }
}
