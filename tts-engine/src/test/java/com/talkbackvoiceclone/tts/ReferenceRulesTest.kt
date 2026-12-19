// SPDX-License-Identifier: Apache-2.0
package com.talkbackvoiceclone.tts

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ReferenceRulesTest {
    @Test
    fun shorterThanTenSecondsIsRejected() {
        val r = ReferenceRules.validateDuration(9.99)
        assertFalse(r.ok)
        assertTrue(r.message!!.contains("demasiado corta"))
    }

    @Test
    fun tenAndThirtySecondsAreAccepted() {
        assertTrue(ReferenceRules.validateDuration(10.0).ok)
        assertTrue(ReferenceRules.validateDuration(15.0).ok)
        assertTrue(ReferenceRules.validateDuration(30.0).ok)
    }

    @Test
    fun longerThanThirtySecondsIsRejected() {
        val r = ReferenceRules.validateDuration(30.01)
        assertFalse(r.ok)
        assertTrue(r.message!!.contains("demasiado larga"))
    }

    @Test
    fun zeroOrInvalidDurationIsRejected() {
        assertFalse(ReferenceRules.validateDuration(0.0).ok)
        assertFalse(ReferenceRules.validateDuration(Double.NaN).ok)
        assertFalse(ReferenceRules.validate(0, 48000).ok)
    }

    @Test
    fun sampleCountConvertsToSeconds() {
        assertEquals(10.0, ReferenceRules.durationSeconds(480_000, 48_000), 1e-9)
        assertEquals(30.0, ReferenceRules.durationSeconds(1_323_000, 44_100), 1e-9)
        assertTrue(ReferenceRules.validate(480_000, 48_000).ok)
        assertTrue(ReferenceRules.validate(1_440_000, 48_000).ok)
        assertFalse(ReferenceRules.validate(1_440_001, 48_000).ok)
    }
}
