package moe.shizuku.manager.stealth

import moe.shizuku.manager.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PackageNameTest {

    @Test
    fun blankInputAsksForAGeneratedName() {
        assertNull("".validatePackageName())
        assertNull("   ".validatePackageName())
    }

    @Test
    fun validNamesPass() {
        for (name in listOf("sample.tool", "sample.tool_name", "a1.b2.c3", " sample.tool ", "Sample.Tool"))
            assertNull(name, name.validatePackageName())
    }

    @Test
    fun emptyPartsAreRejected() {
        for (name in listOf(".sample", "sample..tool", "..")) assert(name.validatePackageName() != null) { name }
    }

    @Test
    fun partsMustStartWithALetter() {
        for (name in listOf("sample.2tool", "2sample.tool", "sample._tool"))
            assertEquals(name, R.string.stealth_error_segment_starts_with_number, name.validatePackageName())
    }

    @Test
    fun theOtherRulesKeepTheirMessages() {
        assertEquals(R.string.stealth_error_invalid_characters, "sample.to-ol".validatePackageName())
        assertEquals(R.string.stealth_error_invalid_characters, "sample. tool".validatePackageName())
        assertEquals(R.string.stealth_error_ends_with_period, "sample.tool.".validatePackageName())
        assertEquals(R.string.stealth_error_needs_two_segments, "sample".validatePackageName())
    }
}
