package moe.shizuku.manager.utils

import moe.shizuku.manager.utils.ShizukuStateMachine.State
import org.junit.Assert.assertEquals
import org.junit.Test

class ShizukuStateTest {

    @Test
    fun aDeathWhileRunningIsACrash() = assertEquals(State.CRASHED, State.RUNNING.afterDeath(idle = false))

    @Test
    fun anAnnouncedIdleExitIsAStop() = assertEquals(State.STOPPED, State.RUNNING.afterDeath(idle = true))

    @Test
    fun aDeathWhileStoppingEndsTheStop() = assertEquals(State.STOPPED, State.STOPPING.afterDeath(idle = false))

    @Test
    fun aStartThatReplacesTheServerKeepsItsState() {
        for (state in listOf(State.STARTING, State.STOPPED, State.CRASHED)) assertEquals(state, state.afterDeath(idle = false))
    }
}
