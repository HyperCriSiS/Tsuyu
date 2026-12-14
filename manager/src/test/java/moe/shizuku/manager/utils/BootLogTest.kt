package moe.shizuku.manager.utils

import moe.shizuku.manager.utils.BootLog.Event.ATTEMPT
import moe.shizuku.manager.utils.BootLog.Event.BOOT
import moe.shizuku.manager.utils.BootLog.Event.FAILED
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
