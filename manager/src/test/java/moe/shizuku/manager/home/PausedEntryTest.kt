package moe.shizuku.manager.home

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PausedEntryTest {

    @Test
    fun entryNamesPackageAndUid() {
        assertEquals("com.example.app:10123", pausedEntry("com.example.app", 10123))
    }

    @Test
    fun onlyTheSamePackageWithTheSameUidMatches() {
        val stored = setOf(pausedEntry("com.example.app", 10123))
        assertTrue(pausedEntry("com.example.app", 10123) in stored)
        // Reinstalled, or the same app of another user.
        assertFalse(pausedEntry("com.example.app", 10124) in stored)
        // Another package that got the UID.
        assertFalse(pausedEntry("com.example.other", 10123) in stored)
    }
}
