package moe.shizuku.manager.home

import moe.shizuku.manager.R
import moe.shizuku.manager.utils.ActivityLog.Event
import org.junit.Assert.assertEquals
import org.junit.Test

class LogIconTest {

    @Test
    fun outcomesStepsAccessAndTheRestGetTheirIcons() {
        assertEquals(R.drawable.ic_check_circle_24, logIcon(Event.SERVICE_STARTED))
        assertEquals(R.drawable.ic_warning_24, logIcon(Event.BOOT_FAILED))
        assertEquals(R.drawable.ic_schedule_24, logIcon(Event.BOOT_WAITING_WIFI))
        assertEquals(R.drawable.ic_lock_open_24, logIcon(Event.APPS_RESUMED))
        assertEquals(R.drawable.ic_lock_24, logIcon(Event.REQUEST_BLOCKED))
        assertEquals(R.drawable.ic_outline_info_24, logIcon(Event.DEVICE_BOOT))
    }

    @Test
    fun everyEventHasTheIconTheHelpGivesItsKind() {
        val icons = mapOf(
            R.drawable.ic_check_circle_24 to setOf(Event.SERVICE_STARTED, Event.PAIRED),
            R.drawable.ic_warning_24 to setOf(Event.BOOT_FAILED, Event.START_FAILED, Event.SERVICE_CRASHED, Event.UNRESPONSIVE, Event.PAIRING_FAILED,
                Event.UPDATE_FAILED, Event.USER_SERVICE_FAILED, Event.ACCESS_LOST),
            R.drawable.ic_schedule_24 to setOf(Event.BOOT_ATTEMPT, Event.BOOT_WAITING_WIFI, Event.BOOT_PORT, Event.START_RETRY, Event.WATCHDOG_RESTART,
                Event.UPDATE_RESTART),
            R.drawable.ic_lock_open_24 to setOf(Event.REQUEST_ALLOWED, Event.ACCESS_GRANTED, Event.APPS_RESUMED),
            R.drawable.ic_lock_24 to setOf(Event.REQUEST_DENIED, Event.REQUEST_BLOCKED, Event.ACCESS_REVOKED, Event.ACCESS_REVOKED_UNUSED, Event.APPS_PAUSED),
            R.drawable.ic_outline_info_24 to setOf(Event.DEVICE_BOOT, Event.APP_UPDATED, Event.UPDATE_FOUND, Event.SERVICE_STOPPED),
        )
        assertEquals(icons, Event.entries.groupBy(::logIcon).mapValues { it.value.toSet() })
    }

    @Test
    fun grantedAccessGetsTheOpenLockAndWithdrawnAccessTheClosedOne() {
        listOf(Event.REQUEST_ALLOWED, Event.ACCESS_GRANTED, Event.APPS_RESUMED)
            .forEach { assertEquals(it.name, R.drawable.ic_lock_open_24, logIcon(it)) }
        listOf(Event.REQUEST_DENIED, Event.REQUEST_BLOCKED, Event.ACCESS_REVOKED, Event.ACCESS_REVOKED_UNUSED, Event.APPS_PAUSED)
            .forEach { assertEquals(it.name, R.drawable.ic_lock_24, logIcon(it)) }
    }
}
