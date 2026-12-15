package moe.shizuku.manager.utils

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdateRestartTest {

    @Test
    fun keepsAServerOfTheSameVersion() {
        assertFalse(UpdateRestart.shouldRestart(appVersion = 120, serverVersion = 120, restartedFor = 0))
        assertFalse(UpdateRestart.shouldRestart(appVersion = 120, serverVersion = 120, restartedFor = 119))
    }

    @Test
    fun replacesAServerOfAnotherVersion() {
        assertTrue(UpdateRestart.shouldRestart(appVersion = 120, serverVersion = 119, restartedFor = 0))
        assertTrue(UpdateRestart.shouldRestart(appVersion = 120, serverVersion = 119, restartedFor = 119))
        // A downgrade of the app.
        assertTrue(UpdateRestart.shouldRestart(appVersion = 119, serverVersion = 120, restartedFor = 120))
    }

    @Test
    fun replacesAServerTooOldToTellItsVersion() {
        assertTrue(UpdateRestart.shouldRestart(appVersion = 120, serverVersion = null, restartedFor = 0))
    }

    @Test
    fun restartsOnlyOncePerAppVersion() {
        assertFalse(UpdateRestart.shouldRestart(appVersion = 120, serverVersion = 119, restartedFor = 120))
        assertFalse(UpdateRestart.shouldRestart(appVersion = 120, serverVersion = null, restartedFor = 120))
    }
}
