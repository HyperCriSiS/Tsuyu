package moe.shizuku.manager.adb

import org.junit.Assert.assertEquals
import org.junit.Test

class SerialQueueTest {

    private val started = mutableListOf<Int>()
    private val queue = SerialQueue<Int> { started += it }

    @Test
    fun startsFirstItemImmediately() {
        queue.add(1)
        assertEquals(listOf(1), started)
    }

    @Test
    fun holdsLaterItemsUntilDone() {
        queue.add(1)
        queue.add(2)
        queue.add(3)
        assertEquals(listOf(1), started)

        queue.done()
        assertEquals(listOf(1, 2), started)

        queue.done()
        assertEquals(listOf(1, 2, 3), started)
    }

    @Test
    fun startsAgainAfterRunningEmpty() {
        queue.add(1)
        queue.done()
        queue.done()
        queue.add(2)
        assertEquals(listOf(1, 2), started)
    }
}
