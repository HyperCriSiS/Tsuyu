package moe.shizuku.manager.receiver

import moe.shizuku.manager.receiver.ShizukuReceiverStarter.Kind
import org.junit.Assert.assertEquals
import org.junit.Test

class StartKindTest {

    /** "Attempt now" and a notification that is put back after a swipe get only what the extras carry. */
    @Test
    fun theActionsOfTheNotificationRepeatTheSameStart() {
        for (prepareOnly in listOf(false, true)) for (force in listOf(false, true)) {
            val extras = HashMap<String, Boolean>()
            val kind = Kind(prepareOnly, force)
            kind.write { key, value -> extras[key] = value }
            assertEquals(kind, Kind.read { extras[it] == true })
        }
    }
}
