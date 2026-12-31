package moe.shizuku.manager.utils

import moe.shizuku.manager.R
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DeathCauseTest {

    private val never = Long.MIN_VALUE / 2
    private val now = 100_000L

    private fun detect(
        adb: Boolean = true, watched: Boolean = true, adbEnabled: Boolean = true, usb: Long = never, screen: Long = never,
    ) = DeathCause.detect(adb, watched, adbEnabled, now, usb, screen)

    @Test
    fun unwatchedProcessNamesNoCause() = assertNull(detect(watched = false, adbEnabled = false, usb = now, screen = now))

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
    fun fixFitsTheDevice() {
        assertEquals(R.string.home_check_death_fix_samsung, DeathCause.USB_DEBUGGING_OFF.fix("samsung", 34, null))
        assertEquals(R.string.home_check_death_fix_samsung, DeathCause.USB_CHANGED.fix("Samsung", 36, null))
        assertEquals(R.string.home_check_death_fix_usb_config, DeathCause.USB_CHANGED.fix("samsung", 33, null))
        assertNull(DeathCause.USB_DEBUGGING_OFF.fix("samsung", 33, null))
        assertEquals(R.string.home_check_death_fix_xiaomi, DeathCause.USB_CHANGED.fix("Xiaomi", 35, null))
        assertEquals(R.string.home_check_death_fix_usb_config, DeathCause.USB_CHANGED.fix("Google", 35, null))
        assertNull(DeathCause.USB_DEBUGGING_OFF.fix("Xiaomi", 35, null))
    }

    @Test
    fun measuredUsbSettingReplacesTheGuess() {
        for (cause in listOf(DeathCause.SCREEN_OFF, DeathCause.USB_CHANGED)) {
            assertNull(cause.fix("samsung", 36, true))
        }
        assertNull(DeathCause.USB_CHANGED.fix("Google", 36, false))
        assertEquals(R.string.home_check_death_fix_screen_off, DeathCause.SCREEN_OFF.fix("Google", 36, false))
        assertNull(DeathCause.USB_DEBUGGING_OFF.fix("Google", 36, true))
    }

    @Test
    fun screenOffGetsTheWirelessFixEverywhere() {
        for (maker in listOf("samsung", "Xiaomi", "Google")) {
            assertEquals(R.string.home_check_death_fix_screen_off, DeathCause.SCREEN_OFF.fix(maker, 35, null))
        }
    }

    @Test
    fun logDetailRoundTrips() {
        assertEquals(DeathCause.USB_CHANGED, DeathCause.of(DeathCause.USB_CHANGED.name))
        assertNull(DeathCause.of(""))
    }

    @Test
    fun `only USB debugging switched off on a device in use counts as the wish of the user`() {
        val now = 100_000L
        assertTrue(DeathCause.isTurnedOffByUser(on = false, inUse = true, now, now - 1_000))
        // Android 17 hides the value.
        assertTrue(DeathCause.isTurnedOffByUser(on = null, inUse = true, now, now - 1_000))
        assertFalse(DeathCause.isTurnedOffByUser(on = true, inUse = true, now, now - 1_000))
        assertFalse(DeathCause.isTurnedOffByUser(on = false, inUse = false, now, now - 1_000))
        // It was off before, and the server ended with wireless debugging.
        assertFalse(DeathCause.isTurnedOffByUser(on = false, inUse = true, now, Long.MIN_VALUE / 2))
    }
}
