package moe.shizuku.manager.service

import moe.shizuku.manager.utils.UserHandleCompat
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import androidx.core.content.ContextCompat
import kotlin.concurrent.thread
import moe.shizuku.manager.MainActivity
import moe.shizuku.manager.receiver.ShizukuReceiverStarter
import moe.shizuku.manager.utils.ShizukuStateMachine

/** Quick Settings tile: shows whether the service runs, and starts or stops it on tap. */
class StateTileService : TileService() {

    private val stateListener: (ShizukuStateMachine.State) -> Unit = { state ->
        qsTile?.apply {
            this.state = if (state == ShizukuStateMachine.State.RUNNING) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
            updateTile()
        }
    }

    override fun onStartListening() = ShizukuStateMachine.addListener(stateListener)

    override fun onStopListening() = ShizukuStateMachine.removeListener(stateListener)

    // Starting or stopping a privileged service must not work from the lock screen.
    override fun onClick() {
        if (isLocked) unlockAndRun { toggle() } else toggle()
    }

    private fun toggle() {
        thread { switchServer(applicationContext, null, ::openApp) }
    }

    private fun openApp() {
        ContextCompat.getMainExecutor(this).execute {
            val intent = Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                startActivityAndCollapse(PendingIntent.getActivity(this, 0, intent, PendingIntent.FLAG_IMMUTABLE))
            } else {
                @Suppress("DEPRECATION", "StartActivityAndCollapseDeprecated")
                startActivityAndCollapse(intent)
            }
        }
    }

    companion object {
        private const val BINDER_WAIT_MS = 3_000L

        /**
         * Starts ([start] true) or stops (false) the server; null toggles it. May block in a process younger than [BINDER_WAIT_MS].
         * [openApp] runs when a start needs the app in the foreground, and in place of a stop that only the main user may ask for.
         */
        fun switchServer(context: Context, start: Boolean?, openApp: () -> Unit) {
            // Without the binder a running server would be restarted instead of stopped. Any other wait would let a
            // stop come after a start that was asked for later.
            ShizukuStateMachine.awaitBinder(BINDER_WAIT_MS)

            when (switchFor(start, ShizukuStateMachine.get(), ShizukuStateMachine.isStopStuck())) {
                Switch.STOP -> if (UserHandleCompat.myUserId() == 0) ShizukuStateMachine.stopByUser() else openApp()
                Switch.START -> if (ShizukuReceiverStarter.canStartInBackground(context)) {
                    ShizukuReceiverStarter.start(context)
                } else openApp()
                Switch.NONE -> Unit
            }
        }

        internal enum class Switch { NONE, STOP, START }

        /** [stuck]: see [ShizukuStateMachine.isStopStuck]. */
        internal fun switchFor(start: Boolean?, state: ShizukuStateMachine.State, stuck: Boolean = false): Switch = when {
            // A stop also ends a start that is queued or on its way.
            start == false -> if (state == ShizukuStateMachine.State.STOPPING) Switch.NONE else Switch.STOP
            stuck -> Switch.START
            // Any other request must not interrupt a start or stop that is still running.
            state == ShizukuStateMachine.State.STARTING || state == ShizukuStateMachine.State.STOPPING -> Switch.NONE
            state == ShizukuStateMachine.State.RUNNING -> if (start == null) Switch.STOP else Switch.NONE
            else -> Switch.START
        }
    }
}
