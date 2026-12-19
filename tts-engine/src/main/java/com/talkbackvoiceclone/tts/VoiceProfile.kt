// SPDX-License-Identifier: Apache-2.0
package com.talkbackvoiceclone.tts

import com.talkbackvoiceclone.tts.audio8.Audio8Engine
import java.util.Locale

/**
 * A zero-shot voice: a transcript and its codec codes [10][frames].
 *
 * The codes are produced by Audio8's codec encoder from up to 10.03 s of reference audio.
 * The transcript must match the recording; it is fed to the model prompt with the codes.
 */
class VoiceProfile(
    val id: String,
    val displayName: String,
    val transcript: String,
    val codes: Array<IntArray>,
    val locale: Locale,
    val referenceAudioPath: String?,
    val bundled: Boolean,
) {
    val frames: Int get() = codes[0].size
    val seconds: Double get() = frames * Audio8Engine.FRAME / Audio8Engine.SR.toDouble()
}
