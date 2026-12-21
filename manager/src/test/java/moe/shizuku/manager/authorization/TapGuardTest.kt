package moe.shizuku.manager.authorization

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TapGuardTest {

    @Test
    fun ignoresTapsUntilTheDialogHasBeenUpForAMoment() {
        assertFalse(tapCounts(null, 1000))
        assertFalse(tapCounts(1000, 1000))
        assertFalse(tapCounts(1000, 1499))
        assertTrue(tapCounts(1000, 1500))
        assertTrue(tapCounts(1000, 60000))
    }

    @Test
    fun ignoresATapFromBeforeTheDialogWasShown() {
        assertFalse(tapCounts(1000, 900))
    }
}
