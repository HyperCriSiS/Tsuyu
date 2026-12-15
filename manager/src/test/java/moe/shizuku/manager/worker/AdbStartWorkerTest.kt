package moe.shizuku.manager.worker

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AdbStartWorkerTest {

    private val old = Any()

    @Test
    fun wirelessDebuggingGoesBackOnOnlyOnATrustedNetwork() {
        assertTrue(AdbStartWorker.turnsBackOn(active = true, wasOn = false, trusted = true))
        assertFalse(AdbStartWorker.turnsBackOn(active = true, wasOn = true, trusted = false))
    }

    @Test
    fun aCanceledSearchOnlyGivesBackWhatWasOn() {
        assertFalse(AdbStartWorker.turnsBackOn(active = false, wasOn = false, trusted = true))
        assertTrue(AdbStartWorker.turnsBackOn(active = false, wasOn = true, trusted = true))
    }

    @Test
    fun aSearchWithoutAPortSwitchesOffWhatItSwitchedOn() {
        assertTrue(AdbStartWorker.turnsOffAfterSearch(found = false, wasOn = false))
        assertFalse(AdbStartWorker.turnsOffAfterSearch(found = false, wasOn = true))
        assertFalse(AdbStartWorker.turnsOffAfterSearch(found = true, wasOn = false))
    }

    @Test
    fun theServerFromBeforeTheAttemptProvesNoStart() = assertFalse(AdbStartWorker.isNewServer(old, old))

    @Test
    fun noServerProvesNoStart() = assertFalse(AdbStartWorker.isNewServer(old, null))

    @Test
    fun anotherServerProvesTheStart() {
        assertTrue(AdbStartWorker.isNewServer(old, Any()))
        assertTrue(AdbStartWorker.isNewServer(null, Any()))
    }
}
