package moe.shizuku.manager.utils

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LogLineTest {

    private fun parse(line: String) = parseLogLine(line) { time, event, detail, start -> listOf(time, event, detail, start) }

    @Test
    fun anEntryOfAStartCarriesItsId() {
        val line = logLine(5, "BOOT_PORT", "5555", "12")
        assertEquals("5\tBOOT_PORT\t5555\t12", line)
        assertEquals(listOf(5L, "BOOT_PORT", "5555", "12"), parse(line))
    }

    @Test
    fun anEntryOutsideAStartLooksAsBefore() {
        assertEquals("5\tPAIRED\t", logLine(5, "PAIRED", ""))
        assertEquals(listOf(5L, "PAIRED", "", ""), parse(logLine(5, "PAIRED", "")))
    }

    @Test
    fun linesFromBeforeStartIdsAreStillRead() {
        assertEquals(listOf(7L, "BOOT_ATTEMPT", "1", ""), parse("7\tBOOT_ATTEMPT\t1"))
        assertEquals(listOf(7L, "SERVICE_STOPPED", "", ""), parse("7\tSERVICE_STOPPED"))
    }

    @Test
    fun theIdSurvivesAnEmptyDetailAndADetailWithBreaks() {
        assertEquals(listOf(5L, "SERVICE_STARTED", "", "3"), parse(logLine(5, "SERVICE_STARTED", "", "3")))
        assertEquals(listOf(5L, "START_FAILED", "a b c", "3"), parse(logLine(5, "START_FAILED", "a\tb\nc", "3")))
    }

    @Test
    fun brokenLinesAreSkipped() {
        assertNull(parse(""))
        assertNull(parse("x\tPAIRED\t"))
    }
}
