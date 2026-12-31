package moe.shizuku.manager.utils

import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.Locale

class AppLanguageTest {

    private val tags = listOf("SYSTEM", "de", "pt-BR", "pt", "zh-CN", "zh-TW")

    private fun best(tag: String) = AppLanguage.bestTag(Locale.forLanguageTag(tag), tags)

    @Test
    fun takesTheSameTagFirst() {
        assertEquals("pt", best("pt"))
        assertEquals("zh-TW", best("zh-TW"))
    }

    @Test
    fun takesTheLanguageForAnotherRegion() = assertEquals("de", best("de-AT"))

    @Test
    fun knowsNoOther() = assertEquals("SYSTEM", best("tlh"))
}
