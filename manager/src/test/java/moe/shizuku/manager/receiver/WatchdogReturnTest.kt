package moe.shizuku.manager.receiver

import moe.shizuku.manager.receiver.WatchdogReturnReceiver.Companion.isDue
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WatchdogReturnTest {

    @Test
    fun `the watchdog comes back after its time or a reboot`() {
        assertFalse(isDue(rebooted = false, now = 999, at = 1_000))
        assertTrue(isDue(rebooted = false, now = 1_000, at = 1_000))
        assertFalse(isDue(rebooted = false, now = 1_000, at = Long.MAX_VALUE))
        // The clock since the boot starts anew, so the old time says nothing.
        assertTrue(isDue(rebooted = true, now = 5, at = Long.MAX_VALUE))
        assertTrue(isDue(rebooted = true, now = 5, at = 1_000))
    }
}
