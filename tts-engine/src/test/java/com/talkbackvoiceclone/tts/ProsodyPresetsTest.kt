// SPDX-License-Identifier: Apache-2.0
package com.talkbackvoiceclone.tts

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

class ProsodyPresetsTest {
    @Test
    fun everyEmotionMapsToProsodyAndEmotionDetail() {
        val seen = HashSet<Pair<Float, Float>>()
        for (emotion in VoiceEmotion.values()) {
            val hint = ProsodyPresets.hint(emotion)
            assertEquals(emotion, hint.emotion)
            assertTrue(hint.rate in ProsodyPresets.MIN_RATE..ProsodyPresets.MAX_RATE)
            assertTrue(hint.pitch in ProsodyPresets.MIN_PITCH..ProsodyPresets.MAX_PITCH)
            assertTrue(hint.volume > 0f)
            assertTrue(hint.valence in -1f..1f)
            assertTrue(hint.arousal in -1f..1f)
            assertTrue(hint.intensity in 0f..1f)
            seen.add(hint.rate to hint.pitch)
        }
        assertTrue(seen.size >= 3)
    }

    @Test
    fun neutralIsNeutral() {
        val hint = ProsodyPresets.hint(VoiceEmotion.NEUTRAL)
        assertTrue(hint.isNeutral)
        assertEquals(1f, hint.rate, 0f)
        assertEquals(1f, hint.pitch, 0f)
    }

    @Test
    fun slidersOverrideRateAndPitchWithinRange() {
        val hint = ProsodyPresets.hint(VoiceEmotion.WARM, rate = 0.5f, pitch = 2.0f)
        assertEquals(ProsodyPresets.MIN_RATE, hint.rate, 0f)
        assertEquals(ProsodyPresets.MAX_PITCH, hint.pitch, 0f)
        val changed = ProsodyPresets.withSliders(hint, 1.1f, 1.05f)
        assertEquals(VoiceEmotion.WARM, changed.emotion)
        assertEquals(1.1f, changed.rate, 0f)
        assertEquals(1.05f, changed.pitch, 0f)
    }
}

class MossPromptRulesTest {
    @Test
    fun cloningWithoutReferenceTextIsRejected() {
        val codes = listOf(IntArray(16) { 0 })
        for (refText in listOf(null, "", "   ")) {
            var threw = false
            try {
                MossPromptRules.requireReferenceText(codes, refText)
            } catch (e: IllegalArgumentException) {
                threw = true
                assertTrue(e.message!!.contains("ref_text"))
            }
            assertTrue("blank ref_text must be rejected", threw)
        }
    }

    @Test
    fun builtInVoiceDoesNotNeedReferenceText() {
        MossPromptRules.requireReferenceText(null, null)
        MossPromptRules.requireReferenceText(emptyList(), null)
    }

    @Test
    fun cloningWithReferenceTextIsAccepted() {
        MossPromptRules.requireReferenceText(listOf(IntArray(16) { 0 }), "Hola, soy Aldo.")
    }
}

class ProsodyProcessorTest {
    private val rate = 48_000
    private fun tone(seconds: Double): FloatArray = FloatArray((rate * seconds).toInt()) {
        (0.3 * sin(2 * PI * 220 * it / rate)).toFloat()
    }

    @Test
    fun neutralReturnsInputUntouched() {
        val x = tone(1.0)
        val y = ProsodyProcessor.process(x, rate, ProsodyHint())
        assertSame(x, y)
    }

    @Test
    fun slowerRateLengthensAudioWithoutNaNs() {
        val x = tone(1.0)
        val hint = ProsodyPresets.hint(VoiceEmotion.SERIOUS) // rate 0.94
        val y = ProsodyProcessor.process(x, rate, hint)
        assertEquals(x.size.toDouble() / hint.rate, y.size.toDouble(), 200.0)
        assertTrue(y.all { it.isFinite() })
        assertTrue(y.any { abs(it) > 0.01f })
    }

    @Test
    fun pitchChangeKeepsDurationWhenRateIsOne() {
        val x = tone(1.0)
        val hint = ProsodyHint(rate = 1f, pitch = 1.1f, volume = 1f)
        val y = ProsodyProcessor.process(x, rate, hint)
        assertEquals(x.size.toDouble(), y.size.toDouble(), 8.0)
        assertTrue(y.all { it.isFinite() })
    }

    @Test
    fun fasterRateShortensAudio() {
        val x = tone(1.0)
        val hint = ProsodyPresets.hint(VoiceEmotion.LIVELY) // rate 1.08
        val y = ProsodyProcessor.process(x, rate, hint)
        assertEquals(x.size.toDouble() / hint.rate, y.size.toDouble(), 200.0)
        assertTrue(y.size < x.size)
    }
}
