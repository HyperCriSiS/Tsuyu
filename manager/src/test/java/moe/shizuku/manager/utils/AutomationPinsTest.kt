package moe.shizuku.manager.utils

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AutomationPinsTest {

    private val a = "ab".repeat(32)
    private val b = "cd".repeat(32)

    @Test
    fun withoutAPinTheTokenAloneDecides() {
        assertNull(AutomationPins.matches(null, listOf(a)))
        assertNull(AutomationPins.matches(null, emptyList()))
    }

    @Test
    fun theSameSignersMatchInAnyOrder() {
        assertEquals(true, AutomationPins.matches(AutomationPins.encode(listOf(a)), listOf(a)))
        assertEquals(true, AutomationPins.matches(AutomationPins.encode(listOf(a, b)), listOf(b, a)))
    }

    @Test
    fun anotherSignerIsRejected() {
        val pinned = AutomationPins.encode(listOf(a))
        assertEquals(false, AutomationPins.matches(pinned, listOf(b)))
        assertEquals(false, AutomationPins.matches(pinned, listOf(a, b)))
        // A pinned app whose signers can no longer be read does not pass either.
        assertEquals(false, AutomationPins.matches(pinned, emptyList()))
    }
}
