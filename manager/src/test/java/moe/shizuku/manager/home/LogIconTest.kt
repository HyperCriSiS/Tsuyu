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
    fun grantedAccessGetsTheOpenLockAndWithdrawnAccessTheClosedOne() {
        listOf(Event.REQUEST_ALLOWED, Event.ACCESS_GRANTED, Event.APPS_RESUMED)
            .forEach { assertEquals(it.name, R.drawable.ic_lock_open_24, logIcon(it)) }
        listOf(Event.REQUEST_DENIED, Event.REQUEST_BLOCKED, Event.ACCESS_REVOKED, Event.ACCESS_REVOKED_UNUSED, Event.APPS_PAUSED)
            .forEach { assertEquals(it.name, R.drawable.ic_lock_24, logIcon(it)) }
    }
}
