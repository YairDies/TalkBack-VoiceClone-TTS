// SPDX-License-Identifier: Apache-2.0
package com.talkbackvoiceclone.tts

import com.talkbackvoiceclone.tts.audio8.Audio8Engine
import java.util.Locale

/**
 * A selectable TTS voice.
 *
 * A user recording keeps the original WAV + transcript in app-private storage; Audio8
 * codes are optional (present only when the Audio8 encoder was downloaded when the voice
 * was recorded). MOSS-TTS-Nano encodes the reference WAV itself with its own codec and
 * caches those frames separately. [mossBuiltin] marks the always-available built-in
 * MOSS voice used before the user records anything.
 */
class VoiceProfile(
    val id: String,
    val displayName: String,
    val transcript: String,
    val codes: Array<IntArray>?,
    val locale: Locale,
    val referenceAudioPath: String?,
    val bundled: Boolean,
    val mossBuiltin: Boolean = false,
) {
    val frames: Int get() = codes?.firstOrNull()?.size ?: 0
    val seconds: Double get() = frames * Audio8Engine.FRAME / Audio8Engine.SR.toDouble()
    val hasAudio8Codes: Boolean get() = codes != null
}
