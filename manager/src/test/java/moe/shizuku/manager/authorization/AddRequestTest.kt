package moe.shizuku.manager.authorization

import org.junit.Assert.assertEquals
import org.junit.Test

class AddRequestTest {

    private class Request(val uid: Int, val code: Int) {
        override fun toString() = "$uid:$code"
    }

    private val requests = ArrayList<Request>()

    private fun add(uid: Int, code: Int) = requests.addRequest(Request(uid, code)) { it.uid }?.toString()

    @Test
    fun otherAppsWaitInTheirOrder() {
        for (uid in 1..3) assertEquals(null, add(uid, 0))
        assertEquals("[1:0, 2:0, 3:0]", requests.toString())
    }

    @Test
    fun anAppThatAsksAgainTakesItsOwnPlace() {
        for (uid in 1..3) add(uid, 0)
        assertEquals("1:0", add(1, 1))
        assertEquals("2:0", add(2, 1))
        assertEquals("2:1", add(2, 2))
        assertEquals("[1:1, 2:2, 3:0]", requests.toString())
    }
}
