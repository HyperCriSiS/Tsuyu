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

    @Test
    fun aNewServerEndsWhatStillWaits() {
        assertTrue(AdbStartWorker.isObsolete(listOf(ENQUEUED), force = true, isNew = true))
        assertTrue(AdbStartWorker.isObsolete(listOf(BLOCKED), force = false, isNew = true))
    }

    @Test
    fun theOldServerKeepsTheRestartThatIsToReplaceIt() {
        assertFalse(AdbStartWorker.isObsolete(listOf(ENQUEUED), force = true, isNew = false))
        assertTrue(AdbStartWorker.isObsolete(listOf(ENQUEUED), force = false, isNew = false))
    }

    @Test
    fun aRunningStartEndsByItself() {
        assertFalse(AdbStartWorker.isObsolete(listOf(RUNNING), force = false, isNew = true))
        assertFalse(AdbStartWorker.isObsolete(emptyList(), force = false, isNew = true))
    }
}
