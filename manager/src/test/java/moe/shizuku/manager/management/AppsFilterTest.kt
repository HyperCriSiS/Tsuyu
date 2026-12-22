package moe.shizuku.manager.management

import org.junit.Assert.assertEquals
import org.junit.Test

class AppsFilterTest {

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
    fun storedSortNamesStay() {
        assertEquals(listOf("NAME", "ALLOWED_FIRST", "DISABLED_FIRST"), AppsSort.values().map { it.name })
    }

    @Test
    fun searchMatchesLabelAndPackageIgnoringCase() {
        assertEquals(listOf("Mango"), labels("MAN", AppsSort.NAME))
        assertEquals(listOf("Berry", "Mango"), labels("org.sample", AppsSort.NAME))
        assertEquals(listOf("apple"), labels(" tools ", AppsSort.NAME))
        assertEquals(emptyList<String>(), labels("nothing", AppsSort.NAME))
    }

    @Test
    fun sameLabelGoesByPackage() {
        val twins = listOf(AppEntry("b.app", "Twin", true), AppEntry("a.app", "Twin", true))
        assertEquals(listOf("a.app", "b.app"), filterApps(twins, "", AppsSort.NAME) { it }.map { it.packageName })
    }

    @Test
    fun returnsTheOriginalItems() {
        val items = listOf(2, 1)
        assertEquals(listOf(1, 2), filterApps(items, "", AppsSort.NAME) { AppEntry("p$it", "App $it", false) })
    }
}
