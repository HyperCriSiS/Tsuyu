package moe.shizuku.manager.service

import moe.shizuku.manager.service.StateTileService.Companion.Switch
import moe.shizuku.manager.service.StateTileService.Companion.switchFor
import moe.shizuku.manager.utils.ShizukuStateMachine.State
import org.junit.Assert.assertEquals
import org.junit.Test

class StateTileServiceTest {

    @Test
    fun aStopAlsoEndsAStartThatIsQueuedOrOnItsWay() {
        for (state in listOf(State.STARTING, State.STOPPED, State.CRASHED, State.RUNNING)) {
            assertEquals(Switch.STOP, switchFor(false, state))
        }
        assertEquals(Switch.NONE, switchFor(false, State.STOPPING))
    }

    @Test
    fun startAndToggleLeaveARunningStartOrStopAlone() {
        for (start in listOf(true, null)) {
            assertEquals(Switch.NONE, switchFor(start, State.STARTING))
            assertEquals(Switch.NONE, switchFor(start, State.STOPPING))
        }
    }

    /** The service hangs and has not ended after a stop. Nothing but a new start leads out of that. */
    @Test
    fun startAndToggleReplaceAServiceThatDoesNotStop() {
        for (start in listOf(true, null)) assertEquals(Switch.START, switchFor(start, State.STOPPING, stuck = true))
        assertEquals(Switch.NONE, switchFor(false, State.STOPPING, stuck = true))
    }

    @Test
    fun startAndToggleFollowTheState() {
        assertEquals(Switch.NONE, switchFor(true, State.RUNNING))
        assertEquals(Switch.STOP, switchFor(null, State.RUNNING))
        for (start in listOf(true, null)) {
            assertEquals(Switch.START, switchFor(start, State.STOPPED))
            assertEquals(Switch.START, switchFor(start, State.CRASHED))
        }
    }
}
