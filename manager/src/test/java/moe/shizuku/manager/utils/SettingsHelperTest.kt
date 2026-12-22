package moe.shizuku.manager.utils

import moe.shizuku.manager.ShizukuSettings.LaunchMethod
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingsHelperTest {

    @Test
    fun keepingAdbKeysTurnsTheExpiryOff() = assertEquals(0L, SettingsHelper.adbKeyTime(keep = true, before = 3_600_000))

    @Test
    fun wirelessHasToStayOnWhereNoStartCanTurnItOn() {
        assertTrue(SettingsHelper.needsWirelessOn(locked = true, granted = true, launchMode = LaunchMethod.ADB))
        assertTrue(SettingsHelper.needsWirelessOn(locked = false, granted = false, launchMode = LaunchMethod.ADB))
        assertFalse(SettingsHelper.needsWirelessOn(locked = false, granted = true, launchMode = LaunchMethod.ADB))
        // No server ran yet that could have granted it.
        assertFalse(SettingsHelper.needsWirelessOn(locked = false, granted = false, launchMode = LaunchMethod.UNKNOWN))
    }

    @Test
    fun turningOffRestoresTheValueFromBefore() = assertEquals(3_600_000L, SettingsHelper.adbKeyTime(keep = false, before = 3_600_000))

    @Test
    fun withoutAKnownValueTheDefaultOfAndroidReturns() =
        assertEquals(SettingsHelper.ADB_KEY_TIME_DEFAULT, SettingsHelper.adbKeyTime(keep = false, before = 0))
}
