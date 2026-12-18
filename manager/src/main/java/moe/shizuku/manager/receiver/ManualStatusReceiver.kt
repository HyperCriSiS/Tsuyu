package moe.shizuku.manager.receiver

import android.content.Context
import android.content.Intent
import android.os.Process
import android.os.SystemClock
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import moe.shizuku.manager.BuildConfig
import moe.shizuku.manager.utils.ShizukuStateMachine
import moe.shizuku.manager.utils.ShizukuStateMachine.State
import kotlin.concurrent.thread

/** Answers an ordered broadcast with the server state, so an automation app can ask instead of waiting for a change. */
class ManualStatusReceiver : AuthenticatedReceiver() {

    companion object {
        // A process that the broadcast has just started gets the binder from the server shortly after,
        // right after an app update only about 3 seconds later.
        private const val BINDER_WAIT_MS = 5_000L
        private const val NEW_PROCESS_MS = 10_000L

        /** Result code 1 while the server runs, 0 otherwise. The data is the state, as in the state broadcast. */
        fun reply(state: State): Pair<Int, String> =
            (if (state == State.RUNNING) 1 else 0) to state.name.lowercase()
    }

    override fun onAuthenticated(context: Context, intent: Intent) {
        if (intent.action != "${BuildConfig.APPLICATION_ID}.STATUS") return

        val pendingResult = goAsync()
        thread {
            try {
                var state = ShizukuStateMachine.get()
                val newProcess = SystemClock.elapsedRealtime() - Process.getStartElapsedRealtime() < NEW_PROCESS_MS
                if (state == State.STOPPED && newProcess) {
                    state = runBlocking {
                        withTimeoutOrNull(BINDER_WAIT_MS) { ShizukuStateMachine.asFlow().first { it == State.RUNNING } }
                    } ?: ShizukuStateMachine.get()
                }
                val (code, data) = reply(state)
                pendingResult.setResult(code, data, null)
            } finally {
                pendingResult.finish()
            }
        }
    }
}
