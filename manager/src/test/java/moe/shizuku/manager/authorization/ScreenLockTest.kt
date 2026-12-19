package moe.shizuku.manager.authorization

import android.hardware.biometrics.BiometricManager
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ScreenLockTest {

    @Test
    fun onlyAMissingScreenLockSkipsTheConfirmation() {
        assertTrue(noScreenLock(BiometricManager.BIOMETRIC_ERROR_NONE_ENROLLED))
        assertTrue(noScreenLock(BiometricManager.BIOMETRIC_ERROR_NO_HARDWARE))
    }

    @Test
    fun everythingElseGoesToThePrompt() {
        assertFalse(noScreenLock(BiometricManager.BIOMETRIC_SUCCESS))
        // Passing errors must not let a grant through unconfirmed.
        assertFalse(noScreenLock(BiometricManager.BIOMETRIC_ERROR_HW_UNAVAILABLE))
        assertFalse(noScreenLock(BiometricManager.BIOMETRIC_ERROR_SECURITY_UPDATE_REQUIRED))
        assertFalse(noScreenLock(-1))
    }
}

class CustomGrantTest {

    @Test
    fun onlyOneMinuteToADayIsACustomGrant() {
        org.junit.Assert.assertEquals(1, customGrantMinutes("1"))
        org.junit.Assert.assertEquals(1440, customGrantMinutes(" 1440 "))
        for (input in listOf("", "0", "-5", "1441", "99999999999", "1.5", "abc")) {
            org.junit.Assert.assertNull(input, customGrantMinutes(input))
        }
    }
}
