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
        if (start && !ShizukuReceiverStarter.canStartInBackground(context)) {
            startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            finish()
        } else thread {
            // Stay until the work is done: a process without an activity may be frozen in the middle of a root start.
            StateTileService.switchServer(context, start) {}
            runOnUiThread { finish() }
        }
    }

    companion object {
        const val ACTION_START = "moe.shizuku.manager.shortcut.START"
    }
}
