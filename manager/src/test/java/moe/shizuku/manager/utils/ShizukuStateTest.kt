package moe.shizuku.manager.utils

import moe.shizuku.manager.utils.ShizukuStateMachine.State
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ShizukuStateTest {

    @Test
    fun aDeathWhileRunningIsACrash() = assertEquals(State.CRASHED, State.RUNNING.afterDeath(idle = false))

    @Test
    fun anAnnouncedIdleExitIsAStop() = assertEquals(State.STOPPED, State.RUNNING.afterDeath(idle = true))

    @Test
    fun aDeathWhileStoppingEndsTheStop() = assertEquals(State.STOPPED, State.STOPPING.afterDeath(idle = false))

    /** USB debugging goes off then, if the user wants that. */
    @Test
    fun onlyAStopByTheUserEndsOne() {
        assertTrue(State.STOPPING.endsStopByUser(byUser = true))
        // Closing the TCP port restarts adbd, and the start that follows needs it.
        assertFalse(State.STOPPING.endsStopByUser(byUser = false))
        for (state in State.entries - State.STOPPING) assertFalse(state.endsStopByUser(byUser = true))
    }

    @Test
    fun aStartThatReplacesTheServerKeepsItsState() {
        for (state in listOf(State.STARTING, State.STOPPED, State.CRASHED)) assertEquals(state, state.afterDeath(idle = false))
    }
}
