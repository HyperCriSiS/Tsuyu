package moe.shizuku.manager.adb

import org.junit.Assert.assertEquals
import org.junit.Test

class PairingDigitsTest {

    @Test
    fun `digits of other scripts become the ones Android compares`() {
        assertEquals("123456", pairingDigits("\u06F1\u06F2\u06F3 \u06F4\u06F5\u06F6"))
        assertEquals("123456", pairingDigits("\u0661\u0662\u0663\u0664\u0665\u0666"))
        assertEquals("012345", pairingDigits(" 012345 "))
    }
}
