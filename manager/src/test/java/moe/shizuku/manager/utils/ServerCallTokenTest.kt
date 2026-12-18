package moe.shizuku.manager.utils

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ServerCallTokenTest {

    private var asked = 0

    private fun server(token: Long?): () -> Long? = { asked++; token }

    @Test
    fun `a call with the kept token is from the server and asks nobody`() {
        assertTrue(UsageInsight.callTokenMatches(42, 42, server(null)))
        assertEquals(0, asked)
    }

    @Test
    fun `a new server is asked for its token`() {
        assertTrue(UsageInsight.callTokenMatches(43, 42, server(43)))
        assertTrue(UsageInsight.callTokenMatches(43, 0, server(43)))
        assertEquals(2, asked)
    }

    @Test
    fun `a call as shell without the token of the server is refused`() {
        assertFalse(UsageInsight.callTokenMatches(0, 42, server(42)))
        assertFalse(UsageInsight.callTokenMatches(7, 42, server(42)))
        // Nothing is kept yet and the app has no token either.
        assertFalse(UsageInsight.callTokenMatches(0, 0, server(42)))
    }

    @Test
    fun `nothing is trusted while the server can't be asked`() {
        assertFalse(UsageInsight.callTokenMatches(43, 42, server(null)))
        assertFalse(UsageInsight.callTokenMatches(0, 0, server(null)))
    }

    @Test
    fun `a server from before the token still reaches the app`() {
        assertTrue(UsageInsight.callTokenMatches(0, 0, server(0)))
        assertTrue(UsageInsight.callTokenMatches(0, 42, server(0)))
    }
}
