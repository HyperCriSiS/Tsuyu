package moe.shizuku.manager.authorization

import moe.shizuku.manager.authorization.AuthorizationManager.GrantState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import rikka.shizuku.server.ServerConstants.FLAG_TIMED
import rikka.shizuku.server.ServerConstants.TIMED_SECONDS_SHIFT

class GrantStateTest {

    private val allowed = 1 shl 1
    private val denied = 1 shl 2
    private fun timed(seconds: Int) = FLAG_TIMED or (seconds shl TIMED_SECONDS_SHIFT)

    @Test
    fun nothingStoredIsOff() {
        val state = GrantState(0, now = 1000)
        assertFalse(state.on)
        assertFalse(state.granted)
        assertFalse(state.denied)
        assertEquals(0, state.timedUntil)
    }

    @Test
    fun permanentGrantIsOnWithoutAnEnd() {
        val state = GrantState(allowed, now = 1000)
        assertTrue(state.on)
        assertTrue(state.granted)
        assertEquals(0, state.timedUntil)
    }

    @Test
    fun timedGrantIsOnButNotGranted() {
        val state = GrantState(timed(3600), now = 1000)
        assertTrue(state.on)
        // Not granted: a list that asks this before a tap would turn the hour into forever.
        assertFalse(state.granted)
        assertEquals(1000 + 3600 * 1000L, state.timedUntil)
    }

    @Test
    fun permanentGrantHidesATimer() {
        assertEquals(0, GrantState(allowed or timed(60), now = 1000).timedUntil)
    }

    @Test
    fun denialIsOff() {
        val state = GrantState(denied, now = 1000)
        assertFalse(state.on)
        assertTrue(state.denied)
    }

    @Test
    fun timedGrantWithoutSecondsLeftIsOff() {
        val state = GrantState(timed(0), now = 1000)
        assertFalse(state.on)
        assertEquals(0, state.timedUntil)
    }
}
