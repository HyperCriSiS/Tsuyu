package moe.shizuku.manager.authorization

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class GrantGraceTest {

    @Before
    fun reset() = GrantGrace.reset()

    @Test
    fun nothingConfirmedIsNotActive() {
        assertFalse(GrantGrace.active(0))
        assertFalse(GrantGrace.active(1000))
    }

    @Test
    fun activeForThirtySeconds() {
        GrantGrace.confirmed(1000)
        assertTrue(GrantGrace.active(1000))
        assertTrue(GrantGrace.active(30_999))
        assertFalse(GrantGrace.active(31_000))
    }

    @Test
    fun aClockBeforeTheConfirmationIsNotActive() {
        GrantGrace.confirmed(1000)
        assertFalse(GrantGrace.active(999))
    }

    @Test
    fun resetEndsIt() {
        GrantGrace.confirmed(1000)
        GrantGrace.reset()
        assertFalse(GrantGrace.active(1001))
    }
}
