package moe.shizuku.manager.utils

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ActivityLogTest {

    private fun isNews(wasRunning: Boolean, running: Boolean, known: String? = "7/4242", run: String? = "7/4242") =
        ActivityLog.isNews(wasRunning, running, known, run)

    @Test
    fun aStartAndAStopAreNewsOnce() {
        assertTrue(isNews(wasRunning = false, running = true))
        assertTrue(isNews(wasRunning = true, running = false, run = null))
        assertFalse(isNews(wasRunning = false, running = false, run = null))
    }

    @Test
    fun connectingToTheSameServerAgainIsNoStart() = assertFalse(isNews(wasRunning = true, running = true))

    @Test
    fun anotherServerIsAStartAlsoIfItsPredecessorEndedUnseen() {
        assertTrue(isNews(wasRunning = true, running = true, run = "7/4300"))
        // The same process ID after a restart of the device.
        assertTrue(isNews(wasRunning = true, running = true, run = "8/4242"))
    }

    /** As with the first server after an update to the version that remembers it. */
    @Test
    fun withoutTheOneFromBeforeNothingIsClaimed() {
        assertFalse(isNews(wasRunning = true, running = true, known = null))
        assertFalse(isNews(wasRunning = true, running = true, run = null))
    }
}
