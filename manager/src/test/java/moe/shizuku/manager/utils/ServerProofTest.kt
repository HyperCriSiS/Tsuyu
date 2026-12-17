package moe.shizuku.manager.utils

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ServerProofTest {

    private val shell = 2000
    private val root = 0
    private val app = 10123

    @Test
    fun `a binder that proved itself is the server`() {
        assertTrue(ServerProof.accepts(shell, proven = true, everProven = true, updated = false))
        assertTrue(ServerProof.accepts(root, proven = true, everProven = true, updated = true))
    }

    @Test
    fun `a binder without proof is refused on a fresh install`() {
        assertFalse(ServerProof.accepts(shell, proven = false, everProven = false, updated = false))
    }

    @Test
    fun `a binder without proof is refused once a server has proven itself`() {
        assertFalse(ServerProof.accepts(shell, proven = false, everProven = true, updated = true))
        assertFalse(ServerProof.accepts(root, proven = false, everProven = true, updated = false))
    }

    @Test
    fun `a server from before the update is taken until one has proven itself`() {
        assertTrue(ServerProof.accepts(shell, proven = false, everProven = false, updated = true))
    }

    @Test
    fun `a binder that an app sent is refused`() {
        assertFalse(ServerProof.accepts(app, proven = true, everProven = true, updated = true))
        assertFalse(ServerProof.accepts(app, proven = false, everProven = false, updated = true))
        assertFalse(ServerProof.accepts(1000, proven = true, everProven = false, updated = true))
    }

    /** The provider is the only way a binder gets into this app, and it asks for the proof first. */
    @Test
    fun `no binder is taken without the check`() {
        val main = File("src/main/java")
        val provider = File(main, "moe/shizuku/manager/ShizukuManagerProvider.kt").readText()
        val sendBinder = provider.indexOf("if (method == ShizukuProvider.METHOD_SEND_BINDER) {")
        val check = provider.indexOf("if (!ServerProof.accepts(", sendBinder)
        assertTrue(sendBinder >= 0 && check > sendBinder)
        assertTrue(provider.substring(check).substringBefore("}").contains("return null"))
        assertTrue(check < provider.indexOf("super.call("))
        assertEquals(provider.indexOf("super.call("), provider.lastIndexOf("super.call("))
        // The shell of rish runs in a process of its own, outside the app.
        val takers = main.walk().filter { it.isFile && "Shizuku.onBinderReceived(" in it.readText() }.map { it.name }.toList()
        assertEquals(listOf("Shell.java"), takers)
        assertFalse(main.walk().any { it.isFile && "enableMultiProcessSupport" in it.readText() })
    }
}
