package moe.shizuku.manager.shell

import android.content.Context
import android.content.Intent
import android.os.IBinder
import android.os.Parcel
import moe.shizuku.manager.utils.Logger.LOGGER
import moe.shizuku.manager.utils.ShizukuStateMachine
import rikka.shizuku.Shizuku

object ShellBinderRequestHandler {

    // rish asks a second time after 4 seconds and gives up after 9.
    private const val BINDER_WAIT_MS = 4_000L

    /** Not for the main thread: the request may have started this process, see [ShizukuStateMachine.awaitBinder]. */
    fun handleRequest(context: Context, intent: Intent): Boolean {
        if (intent.action != "rikka.shizuku.intent.action.REQUEST_BINDER") {
            return false
        }

        // Up to Android 12 an extra of a class that Tsuyu does not know makes this throw, and any app can send one.
        val binder = runCatching { intent.getBundleExtra("data")?.getBinder("binder") }.getOrNull() ?: return false
        ShizukuStateMachine.awaitBinder(BINDER_WAIT_MS)
        val shizukuBinder = Shizuku.getBinder()
        if (shizukuBinder == null) {
            LOGGER.w("Binder not received or Shizuku service not running")
        }

        val data = Parcel.obtain()
        return try {
            data.writeStrongBinder(shizukuBinder)
            data.writeString(context.applicationInfo.sourceDir)
            binder.transact(1, data, null, IBinder.FLAG_ONEWAY)
            true
        } catch (e: Throwable) {
            e.printStackTrace()
            false
        } finally {
            data.recycle()
        }
    }
}
