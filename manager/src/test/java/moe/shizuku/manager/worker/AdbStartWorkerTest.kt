package moe.shizuku.manager.worker

import androidx.work.WorkInfo.State.BLOCKED
import androidx.work.WorkInfo.State.ENQUEUED
import androidx.work.WorkInfo.State.RUNNING
import androidx.work.WorkInfo.State.SUCCEEDED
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

    @Test
    fun wifiRunsAWaitingStartNow() {
        assertTrue(AdbStartWorker.shouldRestart(listOf(ENQUEUED), serverRunning = false, force = false))
        assertTrue(AdbStartWorker.shouldRestart(listOf(SUCCEEDED, BLOCKED), serverRunning = false, force = false))
    }

    @Test
    fun wifiLeavesARunningAttemptAlone() = assertFalse(AdbStartWorker.shouldRestart(listOf(RUNNING, BLOCKED), serverRunning = false, force = false))

    @Test
    fun wifiStartsNothingWithoutAWaitingStart() {
        assertFalse(AdbStartWorker.shouldRestart(emptyList(), serverRunning = false, force = false))
        assertFalse(AdbStartWorker.shouldRestart(listOf(SUCCEEDED), serverRunning = false, force = false))
    }

    @Test
    fun onlyAForcedStartReplacesARunningServer() {
        assertFalse(AdbStartWorker.shouldRestart(listOf(ENQUEUED), serverRunning = true, force = false))
        assertTrue(AdbStartWorker.shouldRestart(listOf(ENQUEUED), serverRunning = true, force = true))
    }
}
