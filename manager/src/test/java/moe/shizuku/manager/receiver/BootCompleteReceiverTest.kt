package moe.shizuku.manager.receiver

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BootCompleteReceiverTest {

    @Test
    fun theSameBootCountsOnce() = assertFalse(isNewBoot(count = 7, handled = 7))

    @Test
    fun aRestartOfTheDeviceIsABoot() {
        assertTrue(isNewBoot(count = 8, handled = 7))
        // Several restarts while the app was force-stopped.
        assertTrue(isNewBoot(count = 12, handled = 7))
    }

    @Test
    fun withoutANoteItIsABoot() = assertTrue(isNewBoot(count = 7, handled = -1))

    @Test
    fun withoutACountItIsABoot() {
        assertTrue(isNewBoot(count = -1, handled = 7))
        assertTrue(isNewBoot(count = -1, handled = -1))
    }
}
