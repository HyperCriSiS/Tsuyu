package moe.shizuku.manager.utils

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RestartBrakeTest {

    private val brake = RestartBrake()

    @Test
    fun pausesAfterThreeQuickEndsInARow() {
        repeat(2) { brake.onEnd(1_000) }
        assertFalse(brake.paused)
        brake.onEnd(RestartBrake.QUICK_MS - 1)
        assertTrue(brake.paused)
    }

    @Test
    fun aServerThatRanForAWhileStartsTheCountAnew() {
        repeat(2) { brake.onEnd(1_000) }
        brake.onEnd(RestartBrake.QUICK_MS)
        repeat(2) { brake.onEnd(1_000) }
        assertFalse(brake.paused)
    }

    @Test
    fun afterThePauseOneMoreQuickEndPausesAgain() {
        repeat(3) { brake.onEnd(1_000) }
        assertFalse(brake.retried)
        brake.retry()
        assertFalse(brake.paused)
        assertTrue(brake.retried)
        brake.onEnd(1_000)
        assertTrue(brake.paused)
    }

    @Test
    fun aServerThatStaysAfterThePauseStartsTheCountAnew() {
        repeat(3) { brake.onEnd(1_000) }
        brake.retry()
        brake.onEnd(RestartBrake.QUICK_MS)
        repeat(2) { brake.onEnd(1_000) }
        assertFalse(brake.paused)
        assertFalse(brake.retried)
    }

    @Test
    fun aStartByTheUserEndsThePause() {
        repeat(3) { brake.onEnd(1_000) }
        brake.reset()
        assertFalse(brake.paused)
    }
}
