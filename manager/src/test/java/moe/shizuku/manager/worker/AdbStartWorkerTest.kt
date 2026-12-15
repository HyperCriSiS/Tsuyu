package moe.shizuku.manager.worker

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AdbStartWorkerTest {

    private val old = Any()

    @Test
    fun theServerFromBeforeTheAttemptProvesNoStart() = assertFalse(AdbStartWorker.isNewServer(old, old))

    @Test
    fun noServerProvesNoStart() = assertFalse(AdbStartWorker.isNewServer(old, null))

    @Test
    fun anotherServerProvesTheStart() {
        assertTrue(AdbStartWorker.isNewServer(old, Any()))
        assertTrue(AdbStartWorker.isNewServer(null, Any()))
    }
}
