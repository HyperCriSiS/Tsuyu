package moe.shizuku.manager

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import kotlin.concurrent.thread
import moe.shizuku.manager.receiver.ShizukuReceiverStarter
import moe.shizuku.manager.service.StateTileService

/** Invisible target of the Start and Stop launcher shortcuts. Not exported: no token protects it. */
class ShortcutActivity : Activity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val start = intent.action == ACTION_START
        val context = applicationContext
        // Opening the app has to happen now: once this activity is gone, the app may no longer start one.
        if (start && !ShizukuReceiverStarter.canStartInBackground(context)) {
            startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } else {
            thread { StateTileService.switchServer(context, start) {} }
        }
        finish()
    }

    companion object {
        const val ACTION_START = "moe.shizuku.manager.shortcut.START"
    }
}
