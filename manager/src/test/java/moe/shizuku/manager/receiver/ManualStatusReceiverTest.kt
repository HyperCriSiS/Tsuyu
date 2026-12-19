package moe.shizuku.manager.receiver

import moe.shizuku.manager.utils.ShizukuStateMachine.State
import org.junit.Assert.assertEquals
import org.junit.Test

class ManualStatusReceiverTest {

    @Test
    fun onlyRunningAnswersOne() {
        assertEquals(1 to "running", ManualStatusReceiver.reply(State.RUNNING))
        for (state in State.entries - State.RUNNING) {
            assertEquals(0 to state.name.lowercase(), ManualStatusReceiver.reply(state))
        }
    }
}
