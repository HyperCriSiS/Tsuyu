package moe.shizuku.manager.utils

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdateRestartTest {

    @Test
    fun versionNameFromTheCode() {
        assertEquals("15.1.1", UpdateRestart.versionName(1501015123))
        assertEquals(null, UpdateRestart.versionName(1452))
        assertEquals("14.3.3-beta", UpdateRestart.versionName(1403031234))
        assertEquals(moe.shizuku.manager.BuildConfig.VERSION_NAME.removeSuffix("-tsuyu"),
            UpdateRestart.versionName(moe.shizuku.manager.BuildConfig.VERSION_CODE))
    }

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

    @Test
    fun aFailedRestartIsRetriedOnce() {
        assertTrue(UpdateRestart.mayRetry(appVersion = 120, restartedFor = 120, retriedFor = 0))
        assertTrue(UpdateRestart.mayRetry(appVersion = 120, restartedFor = 120, retriedFor = 119))
        assertFalse(UpdateRestart.mayRetry(appVersion = 120, restartedFor = 120, retriedFor = 120))
        // A failed start that was no update restart.
        assertFalse(UpdateRestart.mayRetry(appVersion = 120, restartedFor = 119, retriedFor = 0))
    }

    @Test
    fun onlyAReplaceEventCanRecoverAServerExpectedOnThisBootWithTcpMode() {
        assertTrue(UpdateRestart.mayRecoverMissingServer(true, 4, 4, true))
        assertFalse(UpdateRestart.mayRecoverMissingServer(false, 4, 4, true))
        assertFalse(UpdateRestart.mayRecoverMissingServer(true, 4, -1, true))
        assertFalse(UpdateRestart.mayRecoverMissingServer(true, 4, 3, true))
        assertFalse(UpdateRestart.mayRecoverMissingServer(true, -1, -1, true))
        assertFalse(UpdateRestart.mayRecoverMissingServer(true, 4, 4, false))
    }

    @Test
    fun replacesOnlyAServerOfTheSameKind() {
        assertTrue(UpdateRestart.sameKind(serverUid = 0, root = true))
        assertTrue(UpdateRestart.sameKind(serverUid = 2000, root = false))
        assertFalse(UpdateRestart.sameKind(serverUid = 2000, root = true))
        assertFalse(UpdateRestart.sameKind(serverUid = 0, root = false))
    }
}
