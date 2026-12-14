package moe.shizuku.manager.utils

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LivenessProbeTest {

    @Test
    fun answersNeverRestart() {
        val probe = LivenessProbe()
        repeat(5) { assertFalse(probe.onResult(true)) }
    }

    @Test
    fun oneFailureIsNotEnough() {
        val probe = LivenessProbe()
        assertFalse(probe.onResult(false))
        assertFalse(probe.onResult(true))
        assertFalse(probe.onResult(false))
    }

    @Test
    fun twoFailuresInARowRestart() {
        val probe = LivenessProbe()
        assertFalse(probe.onResult(false))
        assertTrue(probe.onResult(false))
    }

    @Test
    fun countingStartsAnewAfterARestart() {
        val probe = LivenessProbe()
        probe.onResult(false)
        assertTrue(probe.onResult(false))
        assertFalse(probe.onResult(false))
        assertTrue(probe.onResult(false))
    }

    @Test
    fun theNextProbeIsDueAnIntervalAfterTheLastOne() {
        assertEquals(300L, LivenessProbe.nextDelay(300, 1000, 1000))
        assertEquals(100L, LivenessProbe.nextDelay(300, 1000, 1200))
        assertEquals(0L, LivenessProbe.nextDelay(300, 1000, 5000))
        // The clock cannot run backwards, but a full interval is the most to wait in any case.
        assertEquals(300L, LivenessProbe.nextDelay(300, 1000, 500))
    }

    @Test
    fun resetForgetsAFailure() {
        val probe = LivenessProbe()
        probe.onResult(false)
        probe.reset()
        assertFalse(probe.onResult(false))
    }
}
