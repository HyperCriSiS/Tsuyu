package moe.shizuku.manager.authorization

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AppLockTest {

    // One test, because the object keeps its state for the whole process, as in the app.
    @Test
    fun asksInANewProcessAndAfterAMinuteAway() {
        AppLock.onScreenStarted(1_000_000)
        assertFalse("a new process", AppLock.isPassed())

        // The lock covers the screen, the user passes, the screen comes back.
        AppLock.onScreenStopped(1_000_100)
        AppLock.pass(1_200_000)
        AppLock.onScreenStarted(1_200_100)
        assertTrue("passed after a long look at the question", AppLock.isPassed())

        // From one screen to the next: the new one starts before the old one stops.
        AppLock.onScreenStarted(1_400_000)
        AppLock.onScreenStopped(1_400_100)
        assertTrue("another screen of Tsuyu", AppLock.isPassed())

        AppLock.onScreenStopped(1_500_000)
        AppLock.onScreenStarted(1_559_999)
        assertTrue("back within a minute", AppLock.isPassed())

        AppLock.onScreenStopped(1_600_000)
        AppLock.onScreenStarted(1_660_000)
        assertFalse("a minute away", AppLock.isPassed())
    }
}
