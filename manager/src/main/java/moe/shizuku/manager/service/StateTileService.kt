package moe.shizuku.manager.service

import android.app.PendingIntent
import android.content.Intent
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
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

    override fun onClick() {
        val context = applicationContext
        if (ShizukuStateMachine.isRunning()) {
            ShizukuStateMachine.stopByUser()
        } else if (ShizukuReceiverStarter.canStartInBackground(context)) {
            // A root start blocks until the shell returns.
            thread { ShizukuReceiverStarter.start(context, true) }
        } else {
            val intent = Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                startActivityAndCollapse(PendingIntent.getActivity(this, 0, intent, PendingIntent.FLAG_IMMUTABLE))
            } else {
                @Suppress("DEPRECATION", "StartActivityAndCollapseDeprecated")
                startActivityAndCollapse(intent)
            }
        }
    }
}
