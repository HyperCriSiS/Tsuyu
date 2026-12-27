package moe.shizuku.manager.utils

import moe.shizuku.manager.utils.BootLog.Event.ATTEMPT
import moe.shizuku.manager.utils.BootLog.Event.BOOT
import moe.shizuku.manager.utils.BootLog.Event.FAILED
import moe.shizuku.manager.utils.BootLog.Event.RETRY
import moe.shizuku.manager.utils.BootLog.Event.STARTED
import moe.shizuku.manager.utils.BootLog.Event.WAITING_WIFI
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BootLogTest {

    @Test
    fun recordsStepsAfterBoot() {
        assertTrue(BootLog.accepts(listOf(BOOT), ATTEMPT))
        assertTrue(BootLog.accepts(listOf(BOOT, ATTEMPT, WAITING_WIFI), STARTED))
    }

    @Test
    fun ignoresRestartsAfterTheBootStartFinished() {
        assertFalse(BootLog.accepts(listOf(BOOT, ATTEMPT, STARTED), ATTEMPT))
        assertFalse(BootLog.accepts(listOf(BOOT, ATTEMPT, FAILED), STARTED))
    }

    @Test
    fun aStartThatWorksAfterARetryIsRecorded() {
        assertTrue(BootLog.accepts(listOf(BOOT, ATTEMPT, RETRY), ATTEMPT))
        assertTrue(BootLog.accepts(listOf(BOOT, ATTEMPT, RETRY, ATTEMPT, RETRY, ATTEMPT), STARTED))
    }

    @Test
    fun aRetryDoesNotEndTheStartInTheLogTab() {
        for (boot in listOf(true, false)) {
            val retry = BootLog.activityEvent(RETRY, boot)!!
            assertTrue(ActivityLog.ofStart(retry))
            assertFalse(ActivityLog.endsStart(retry))
            // Only the failure that is final ends it.
            assertTrue(ActivityLog.endsStart(BootLog.activityEvent(FAILED, boot)!!))
        }
        assertTrue(BootLog.activityEvent(FAILED, boot = true) == ActivityLog.Event.BOOT_FAILED)
        assertTrue(BootLog.activityEvent(FAILED, boot = false) == ActivityLog.Event.START_FAILED)
        // The steps of a start that is not the one on boot are not logged.
        assertTrue(BootLog.activityEvent(ATTEMPT, boot = true) == ActivityLog.Event.BOOT_ATTEMPT)
        assertTrue(BootLog.activityEvent(ATTEMPT, boot = false) == null)
        assertTrue(BootLog.activityEvent(STARTED, boot = true) == null)
    }

    @Test
    fun aLongWaitKeepsTheBootLine() {
        val lines = (0..100).toList()
        val kept = BootLog.trim(lines)
        assertTrue(kept.size == 30 && kept.first() == 0 && kept.last() == 100)
        assertTrue(BootLog.trim(listOf(0, 1)) == listOf(0, 1))
    }

    @Test
    fun aStopEndsOnlyAStartThatIsUnderWay() {
        assertTrue(BootLog.isUnderWay(listOf(BOOT, WAITING_WIFI)))
        assertTrue(BootLog.isUnderWay(listOf(BOOT, ATTEMPT, RETRY)))
        // How it went stays on the home screen, whatever is stopped later.
        assertFalse(BootLog.isUnderWay(listOf(BOOT, ATTEMPT, STARTED)))
        assertFalse(BootLog.isUnderWay(listOf(BOOT, ATTEMPT, FAILED)))
        assertFalse(BootLog.isUnderWay(emptyList()))
    }

    @Test
    fun ignoresStartsWithoutBoot() {
        assertFalse(BootLog.accepts(emptyList(), STARTED))
        assertFalse(BootLog.accepts(listOf(ATTEMPT), STARTED))
    }

    @Test
    fun aNewBootIsAlwaysRecorded() {
        assertTrue(BootLog.accepts(listOf(BOOT, STARTED), BOOT))
    }

    @Test
    fun aLogOfAnEarlierBootDoesNotCount() {
        val log = listOf(BootLog.Entry(0, BOOT, "7"), BootLog.Entry(1, ATTEMPT, "1"))
        assertTrue(BootLog.ofBoot(log, 7) == log)
        assertTrue(BootLog.ofBoot(log, 8).isEmpty())
        // Written before the boot count was stored.
        assertTrue(BootLog.ofBoot(listOf(BootLog.Entry(0, BOOT, "")), 8).isEmpty())
    }
}
