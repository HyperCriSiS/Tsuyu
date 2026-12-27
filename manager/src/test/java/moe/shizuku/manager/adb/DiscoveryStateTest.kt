package moe.shizuku.manager.adb

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DiscoveryStateTest {

    private val calls = mutableListOf<String>()
    private val state = DiscoveryState({ calls += "discover" }, { calls += "stop" })

    @Test
    fun stopBeforeTheSearchStartedIsCarriedOutOnceItDid() {
        state.start()
        state.stop()
        assertEquals(listOf("discover"), calls)

        state.onStarted()
        assertEquals(listOf("discover", "stop"), calls)
    }

    @Test
    fun startBeforeTheSearchStoppedIsCarriedOutOnceItDid() {
        state.start()
        state.onStarted()
        state.stop()
        state.start()
        assertEquals(listOf("discover", "stop"), calls)

        state.onStopped()
        assertEquals(listOf("discover", "stop", "discover"), calls)
    }

    @Test
    fun aSearchThatIsWantedAgainBeforeItStartedKeepsRunning() {
        state.start()
        state.stop()
        state.start()
        state.onStarted()
        assertEquals(listOf("discover"), calls)
    }

    @Test
    fun startAfterAFailedStartSearchesAgain() {
        state.start()
        state.onStartFailed()
        assertFalse(state.wanted)

        state.start()
        assertEquals(listOf("discover", "discover"), calls)
    }

    /** As after a "no" to the device picker of Android 17, which would come back with every new search. */
    @Test
    fun aSearchThatAndroidEndsIsOverUntilTheNextStart() {
        state.start()
        state.onStarted()
        assertTrue(state.onStopped())
        assertEquals(listOf("discover"), calls)
        assertFalse(state.wanted)

        state.start()
        assertEquals(listOf("discover", "discover"), calls)
    }

    @Test
    fun aStopOnRequestIsNoEndByAndroid() {
        state.start()
        state.onStarted()
        state.stop()
        assertFalse(state.onStopped())
    }

    @Test
    fun repeatedCallsDoNotRepeatTheSearch() {
        state.start()
        state.start()
        state.onStarted()
        state.stop()
        state.stop()
        assertEquals(listOf("discover", "stop"), calls)
    }
}
