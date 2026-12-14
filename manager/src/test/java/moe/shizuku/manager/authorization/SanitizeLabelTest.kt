package moe.shizuku.manager.authorization

import org.junit.Assert.assertEquals
import org.junit.Test

class SanitizeLabelTest {

    @Test
    fun keepsOrdinaryLabels() {
        assertEquals("Example App", sanitizeLabel("Example App"))
        assertEquals("Beispiel Äpp 例", sanitizeLabel("Beispiel Äpp 例"))
    }

    @Test
    fun stripsBidiControls() {
        val controls = "؜‎‏‪‫‬‭‮⁦⁧⁨⁩"
        assertEquals("", sanitizeLabel(controls))
        assertEquals("Example App", sanitizeLabel("Exa‮mple ⁦App⁩"))
    }

    @Test
    fun stripsOtherControlCharacters() {
        assertEquals("ab", sanitizeLabel("a\u0000\u0007\u007F\u0085b"))
    }

    @Test
    fun collapsesAndTrimsWhitespace() {
        assertEquals("a b c", sanitizeLabel(" \n a \t\r\n b   c  "))
        assertEquals("a b", sanitizeLabel("a ‮ b"))
    }

    @Test
    fun capsTheLength() {
        assertEquals("a".repeat(64), sanitizeLabel("a".repeat(64)))
        assertEquals("a".repeat(64) + "…", sanitizeLabel("a".repeat(65)))
    }

    @Test
    fun doesNotSplitASurrogatePair() {
        assertEquals("a".repeat(63) + "…", sanitizeLabel("a".repeat(63) + "😀b"))
    }
}
