package moe.shizuku.manager

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NewInstallationTest {

    @Test
    fun onlyTheFirstStartOfANewInstallationForgetsTheOldOne() {
        assertTrue(ShizukuSettings.isNewInstallation(false, 1000, 1000))
        assertFalse(ShizukuSettings.isNewInstallation(true, 1000, 1000))
    }

    @Test
    fun anUpdateForgetsNothing() {
        // The version before knew no mark.
        assertFalse(ShizukuSettings.isNewInstallation(false, 1000, 2000))
        assertFalse(ShizukuSettings.isNewInstallation(true, 1000, 2000))
    }
}
