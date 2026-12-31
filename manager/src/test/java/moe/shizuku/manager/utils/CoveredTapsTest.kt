package moe.shizuku.manager.utils

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CoveredTapsTest {

    @Test
    fun `a window over the tap counts everywhere, one beside it only where the text matters`() {
        assertFalse(isCovered(0, anywhere = true))
        assertTrue(isCovered(1, anywhere = false))
        assertTrue(isCovered(1, anywhere = true))
        assertFalse(isCovered(2, anywhere = false))
        assertTrue(isCovered(2, anywhere = true))
    }
}
