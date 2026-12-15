package moe.shizuku.manager.home

import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.Locale

class AppRowLabelTest {

    @Test
    fun uniqueLabelsStayAsTheyAre() {
        assertEquals(listOf("One", "Two"), distinctLabels(listOf("One" to "com.example.one", "Two" to "com.example.two")))
    }

    @Test
    fun equalLabelsShowTheirPackage() {
        assertEquals(
            listOf("Same (com.example.one)", "Other", "Same (com.example.two)"),
            distinctLabels(listOf("Same" to "com.example.one", "Other" to "com.example.other", "Same" to "com.example.two"))
        )
    }

    @Test
    fun sameAppInAnotherProfileIsToldApartByItsLabel() {
        assertEquals(
            listOf("App", "App - Work (10)"),
            distinctLabels(listOf("App" to "com.example.app", "App - Work (10)" to "com.example.app"))
        )
    }

    @Test
    fun bulkLabelNamesTheCountOnlyWhileRowsAreHidden() {
        assertEquals("Turn all off", bulkLabel("Turn all off", 10, 10, Locale.US))
        assertEquals("Turn all off (10)", bulkLabel("Turn all off", 10, 2, Locale.US))
        assertEquals("Turn all off (10)", bulkLabel("Turn all off", 10, 0, Locale.US))
    }
}
