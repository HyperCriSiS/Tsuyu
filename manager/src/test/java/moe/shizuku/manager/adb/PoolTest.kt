package moe.shizuku.manager.adb

import org.junit.Assert.assertEquals
import org.junit.Test

class PoolTest {

    private var made = 0
    private val pool = Pool { ++made }

    @Test
    fun oneThatNeverComesBackDoesNotBlockTheNext() {
        assertEquals(1, pool.take())
        assertEquals(2, pool.take())
    }

    @Test
    fun usesAgainWhatCameBack() {
        val first = pool.take()
        pool.give(first)
        assertEquals(first, pool.take())
        assertEquals(1, made)
    }
}
