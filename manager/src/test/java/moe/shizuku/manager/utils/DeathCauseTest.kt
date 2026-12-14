package moe.shizuku.manager.utils

import moe.shizuku.manager.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DeathCauseTest {

    private val never = Long.MIN_VALUE / 2
    private val now = 100_000L

    private fun detect(adb: Boolean = true, adbEnabled: Boolean = true, usb: Long = never, screen: Long = never) =
        DeathCause.detect(adb, adbEnabled, now, usb, screen)

    @Test
    fun noSignalNamesNoCause() = assertNull(detect())

    @Test
    fun rootServerIsNeverExplained() = assertNull(detect(adb = false, adbEnabled = false, usb = now, screen = now))

    @Test
    fun usbDebuggingOffWins() = assertEquals(DeathCause.USB_DEBUGGING_OFF, detect(adbEnabled = false, usb = now, screen = now))

    @Test
    fun usbChangeBeatsScreenOff() = assertEquals(DeathCause.USB_CHANGED, detect(usb = now - 1_000, screen = now - 2_000))

    @Test
    fun screenOffWithinWindow() = assertEquals(DeathCause.SCREEN_OFF, detect(screen = now - DeathCause.WINDOW_MS))

    @Test
    fun oldEventsAreIgnored() = assertNull(detect(usb = now - DeathCause.WINDOW_MS - 1, screen = now - 60_000))

    @Test
    fun eventsAfterTheDeathAreIgnored() = assertNull(detect(usb = now + 1, screen = now + 1))

    @Test
    fun fixFitsTheManufacturer() {
        assertEquals(R.string.home_check_death_fix_samsung, DeathCause.USB_DEBUGGING_OFF.fix("samsung"))
        assertEquals(R.string.home_check_death_fix_samsung, DeathCause.SCREEN_OFF.fix("Samsung"))
        assertEquals(R.string.home_check_death_fix_xiaomi, DeathCause.USB_CHANGED.fix("Xiaomi"))
        assertEquals(R.string.home_check_death_fix_usb_config, DeathCause.SCREEN_OFF.fix("Google"))
        assertNull(DeathCause.USB_DEBUGGING_OFF.fix("Xiaomi"))
    }

    @Test
    fun logDetailRoundTrips() {
        assertEquals(DeathCause.USB_CHANGED, DeathCause.of(DeathCause.USB_CHANGED.name))
        assertNull(DeathCause.of(""))
    }
}
