package moe.shizuku.manager.management

import org.junit.Assert.assertEquals
import org.junit.Test

class AppsCacheTest {

    @Test
    fun roundTripKeepsPackageLabelAndState() {
        val apps = listOf(
            AppEntry("com.example.app", "Example", true, "/data/app/example/base.apk", 2130837504, 10123, 1798400000000),
            AppEntry("org.sample.tool", "Tab\tin the label", false),
        )
        assertEquals(apps, AppsCache.decode(AppsCache.encode(apps)))
    }

    @Test
    fun lineBreakInALabelDoesNotSplitTheEntry() {
        val stored = AppsCache.decode(AppsCache.encode(listOf(AppEntry("com.example.app", "Two\nlines", true))))
        assertEquals(listOf(AppEntry("com.example.app", "Two lines", true)), stored)
    }

    @Test
    fun emptyAndBrokenTextGiveNoEntries() {
        assertEquals(emptyList<AppEntry>(), AppsCache.decode(""))
        assertEquals(emptyList<AppEntry>(), AppsCache.decode("garbage\n1\tonly.two\n1\tcom.example.app\t/base.apk\tno number\t10123\t0\tExample"))
        // From a version that did not store the last use yet.
        assertEquals(emptyList<AppEntry>(), AppsCache.decode("1\tcom.example.app\t/base.apk\t0\t10123\tExample"))
        // Cut off before the label.
        assertEquals(emptyList<AppEntry>(), AppsCache.decode("1\tcom.example.app\t/base.apk\t0\t10123"))
    }
}
