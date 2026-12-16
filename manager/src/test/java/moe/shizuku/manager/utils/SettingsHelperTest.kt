package moe.shizuku.manager.utils

import org.junit.Assert.assertEquals
import org.junit.Test

class SettingsHelperTest {

    @Test
    fun keepingAdbKeysTurnsTheExpiryOff() = assertEquals(0L, SettingsHelper.adbKeyTime(keep = true, before = 3_600_000))

    @Test
    fun turningOffRestoresTheValueFromBefore() = assertEquals(3_600_000L, SettingsHelper.adbKeyTime(keep = false, before = 3_600_000))

    @Test
    fun withoutAKnownValueTheDefaultOfAndroidReturns() =
        assertEquals(SettingsHelper.ADB_KEY_TIME_DEFAULT, SettingsHelper.adbKeyTime(keep = false, before = 0))
}
