package moe.shizuku.manager.authorization

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TapGuardTest {

    private val guard = TapGuard()

    @Test
    fun ignoresTapsUntilTheDialogHasHadTheFocusForAMoment() {
        assertFalse(guard.counts(1000))
        guard.onDraw(900)
        guard.onFocus(true, 1000)
        assertFalse(guard.counts(1000))
        assertFalse(guard.counts(1499))
        assertTrue(guard.counts(1500))
        assertTrue(guard.counts(60000))
    }

    @Test
    fun ignoresATapFromBeforeTheFocus() {
        guard.onFocus(true, 1000)
        assertFalse(guard.counts(900))
    }

    @Test
    fun startsAgainWhenSomethingCoveredTheDialog() {
        guard.onFocus(true, 1000)
        guard.onFocus(false, 5000)
        guard.onDraw(5100)
        assertFalse(guard.counts(6000))
        guard.onFocus(true, 7000)
        assertFalse(guard.counts(7499))
        assertTrue(guard.counts(7500))
    }

    @Test
    fun countsFromTheFirstFrameWithoutAnyFocus() {
        guard.onFocus(false, 900)
        guard.onDraw(1000)
        guard.onDraw(1400)
        assertFalse(guard.counts(1499))
        assertTrue(guard.counts(1500))
    }
}
