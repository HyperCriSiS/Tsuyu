package moe.shizuku.manager.utils

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Test

class SafeCopyTest {

    private val data = ByteArray(100_000) { it.toByte() }

    @Test
    fun sha256MatchesTheKnownVector() {
        assertEquals(
            "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
            "abc".byteInputStream().sha256(),
        )
    }

    @Test
    fun sha256CoversDataLargerThanOneChunk() {
        val whole = java.security.MessageDigest.getInstance("SHA-256").digest(data).joinToString("") { "%02x".format(it) }
        assertEquals(whole, data.inputStream().sha256())
    }

    @Test
    fun aCompleteCopyPasses() {
        val target = ByteArrayOutputStream()
        copyVerified(data::inputStream, { target }, { ByteArrayInputStream(target.toByteArray()) })
        assertEquals(data.toList(), target.toByteArray().toList())
    }

    @Test
    fun aDestinationThatCannotBeOpenedFails() {
        assertThrows(IOException::class.java) { copyVerified(data::inputStream, { null }, { null }) }
    }

    @Test
    fun aDestinationThatDropsTheDataFails() {
        val sink = object : OutputStream() {
            override fun write(b: Int) {}
        }
        assertThrows(IOException::class.java) {
            copyVerified(data::inputStream, { sink }, { ByteArrayInputStream(data.copyOf(10)) })
        }
        assertThrows(IOException::class.java) { copyVerified(data::inputStream, { sink }, { null }) }
    }

    @Test
    fun aRejectedFileIsNeverKept() {
        val dir = Files.createTempDirectory("test").toFile()
        try {
            val target = File(dir, "key")
            assertThrows(IllegalStateException::class.java) { target.replaceIfAccepted("bad".byteInputStream()) { false } }
            assertFalse(target.exists())
            assertEquals(emptyList<String>(), dir.list()!!.toList())

            target.writeText("old")
            assertThrows(IllegalStateException::class.java) { target.replaceIfAccepted("bad".byteInputStream()) { false } }
            assertEquals("old", target.readText())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun anAcceptedFileReplacesTheOldOne() {
        val dir = Files.createTempDirectory("test").toFile()
        try {
            val target = File(dir, "key").apply { writeText("old") }
            target.replaceIfAccepted("new".byteInputStream()) { it.readText() == "new" }
            assertEquals("new", target.readText())
            assertEquals(listOf("key"), dir.list()!!.toList())
        } finally {
            dir.deleteRecursively()
        }
    }
}
