package moe.shizuku.manager.utils

import moe.shizuku.manager.utils.StartReason.Entry
import moe.shizuku.manager.utils.StartReason.Reason
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class StartReasonTest {

    @Test
    fun showsTheReasonOfTheCurrentRun() {
        assertEquals(Entry(Reason.BOOT, 1000, ""), StartReason.parse("7/4242\t1000\tBOOT\t", "7/4242"))
        assertEquals(Entry(Reason.APP, 1000, "com.example.app"), StartReason.parse("7/4242\t1000\tAPP\tcom.example.app", "7/4242"))
    }

    @Test
    fun showsNothingForAnotherRun() {
        // Another server process, the same PID after a reboot, and a server whose PID is unknown.
        assertNull(StartReason.parse("7/4242\t1000\tWATCHDOG\t", "7/4300"))
        assertNull(StartReason.parse("7/4242\t1000\tWATCHDOG\t", "8/4242"))
        assertNull(StartReason.parse("7/4242\t1000\tWATCHDOG\t", null))
    }

    @Test
    fun showsNothingWithoutAReadableEntry() {
        assertNull(StartReason.parse(null, "7/4242"))
        assertNull(StartReason.parse("7/4242\t1000\tBOOT", "7/4242"))
        assertNull(StartReason.parse("7/4242\tsoon\tBOOT\t", "7/4242"))
        assertNull(StartReason.parse("7/4242\t1000\tUNKNOWN\t", "7/4242"))
    }
}
