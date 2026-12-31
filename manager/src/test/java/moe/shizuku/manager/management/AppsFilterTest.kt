package moe.shizuku.manager.management

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.TimeZone

class AppsFilterTest {

    @Test
    fun largeTextOnASmallScreenIsNarrow() {
        assertFalse(isNarrow(360, 1f))
        assertFalse(isNarrow(411, 1.15f))
        assertTrue(isNarrow(360, 1.3f))
        assertTrue(isNarrow(411, 2f))
    }

    private val apps = listOf(
        AppEntry("com.example.zebra", "Zebra", true),
        AppEntry("com.example.tools", "apple", false),
        AppEntry("org.sample.mango", "Mango", true),
        AppEntry("org.sample.berry", "Berry", false),
    )

    private fun labels(query: String, sort: AppsSort) = filterApps(apps, query, sort) { it }.map { it.label }

    @Test
    fun sortsByNameIgnoringCase() {
        assertEquals(listOf("apple", "Berry", "Mango", "Zebra"), labels("", AppsSort.NAME))
    }

    @Test
    fun allowedFirstKeepsNameOrderInsideEachGroup() {
        assertEquals(listOf("Mango", "Zebra", "apple", "Berry"), labels("", AppsSort.ALLOWED_FIRST))
    }

    @Test
    fun disabledFirstKeepsNameOrderInsideEachGroup() {
        assertEquals(listOf("apple", "Berry", "Mango", "Zebra"), labels("", AppsSort.DISABLED_FIRST))
        assertEquals(listOf("Berry", "Mango"), labels("org.sample", AppsSort.DISABLED_FIRST))
    }

    @Test
    fun lastUsedComesFirstAndUnknownLastByName() {
        val times = mapOf("Berry" to 2_000L, "Zebra" to 3_000L)
        val used = apps.map { it.copy(lastUsed = times[it.label] ?: 0) }
        assertEquals(listOf("Zebra", "Berry", "apple", "Mango"), filterApps(used, "", AppsSort.LAST_USED) { it }.map { it.label })
    }

    @Test
    fun anAppThatIsUsedMovesOnlyWhenTheOrderIsRenewed() {
        val order = StableOrder()
        fun sorted(items: List<AppEntry>) = filterApps(items, "", AppsSort.LAST_USED) { order.sortedAs(it) }.map { it.label }
        sorted(apps)
        val used = apps.map { if (it.label == "Zebra") it.copy(lastUsed = 1_000) else it }
        assertEquals(listOf("apple", "Berry", "Mango", "Zebra"), sorted(used))
        order.renew()
        assertEquals(listOf("Zebra", "apple", "Berry", "Mango"), sorted(used))
    }

    @Test
    fun daysAreThoseOfTheCalendarInTheTimeZone() {
        val hour = 3_600_000L
        val midnight = 1_798_416_000_000L // 2026-12-28 00:00 UTC
        val utc = TimeZone.getTimeZone("UTC")
        assertEquals(0, daysAgo(midnight, midnight + 23 * hour, utc))
        assertEquals(1, daysAgo(midnight - 1, midnight, utc))
        assertEquals(6, daysAgo(midnight - 6 * 24 * hour, midnight, utc))
        assertEquals(-1, daysAgo(midnight + 24 * hour, midnight, utc))
        // In Berlin the new day has begun an hour earlier.
        assertEquals(0, daysAgo(midnight - hour, midnight, TimeZone.getTimeZone("Europe/Berlin")))
    }

    @Test
    fun storedSortNamesStay() {
        assertEquals(listOf("NAME", "ALLOWED_FIRST", "DISABLED_FIRST", "LAST_USED"), AppsSort.values().map { it.name })
    }

    @Test
    fun searchMatchesLabelAndPackageIgnoringCase() {
        assertEquals(listOf("Mango"), labels("MAN", AppsSort.NAME))
        assertEquals(listOf("Berry", "Mango"), labels("org.sample", AppsSort.NAME))
        assertEquals(listOf("Berry", "Mango"), labels("ORG.Sample", AppsSort.NAME))
        assertEquals(listOf("apple"), labels(" tools ", AppsSort.NAME))
        assertEquals(emptyList<String>(), labels("nothing", AppsSort.NAME))
    }

    @Test
    fun sameLabelGoesByPackage() {
        val twins = listOf(AppEntry("b.app", "Twin", true), AppEntry("a.app", "Twin", true))
        assertEquals(listOf("a.app", "b.app"), filterApps(twins, "", AppsSort.NAME) { it }.map { it.packageName })
    }

    @Test
    fun anAppStaysAtItsPlaceUntilTheOrderIsRenewed() {
        val order = StableOrder()
        fun sorted(items: List<AppEntry>) = filterApps(items, "", AppsSort.DISABLED_FIRST) { order.sortedAs(it) }.map { it.label }
        assertEquals(listOf("apple", "Berry", "Mango", "Zebra"), sorted(apps))
        val allowed = apps.map { if (it.label == "apple") it.copy(granted = true) else it }
        assertEquals(listOf("apple", "Berry", "Mango", "Zebra"), sorted(allowed))
        // A new app goes to its place at once.
        assertEquals(listOf("apple", "Berry", "Cherry", "Mango", "Zebra"),
            sorted(allowed + AppEntry("org.sample.cherry", "Cherry", false)))
        order.renew()
        assertEquals(listOf("Berry", "apple", "Mango", "Zebra"), sorted(allowed))
    }

    @Test
    fun theSameAppInTwoProfilesKeepsTwoPlaces() {
        val order = StableOrder()
        val twins = listOf(AppEntry("a.app", "Twin", false, uid = 10100), AppEntry("a.app", "Twin", true, uid = 1010100))
        assertEquals(listOf(1010100, 10100), filterApps(twins, "", AppsSort.ALLOWED_FIRST) { order.sortedAs(it) }.map { it.uid })
    }

    @Test
    fun returnsTheOriginalItems() {
        val items = listOf(2, 1)
        assertEquals(listOf(1, 2), filterApps(items, "", AppsSort.NAME) { AppEntry("p$it", "App $it", false) })
    }
}
