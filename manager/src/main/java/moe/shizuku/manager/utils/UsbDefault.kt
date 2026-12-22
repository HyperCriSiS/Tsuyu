package moe.shizuku.manager.utils

import android.content.Context
import android.os.Build
import android.os.IBinder
import android.os.SystemClock
import android.util.Log
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import kotlin.concurrent.thread
import moe.shizuku.manager.AppConstants
import moe.shizuku.manager.ShizukuSettings
import moe.shizuku.manager.receiver.ShizukuReceiverStarter
import rikka.shizuku.Shizuku
import rikka.shizuku.ShizukuBinderWrapper
import rikka.shizuku.SystemServiceHelper

/**
 * "Default USB configuration" of the developer options. With anything but "No data transfer" Android switches
 * USB off when the screen locks and on again when it unlocks. Each switch restarts adbd, and a server that was
 * started over adb dies with it.
 */
object UsbDefault {

    private const val KEY = "usb_default_switches"
    private const val NONE = 0L

    // How long adbd may take to go down after the change.
    private const val SETTLE_MS = 5_000L
    private const val ANSWER_TIMEOUT_MS = 3_000L

    /** Whether USB switches with the screen lock, as last read. Null while it is not known. */
    fun switches(): Boolean? = ShizukuSettings.getLocalPreferences().run { if (contains(KEY)) getBoolean(KEY, false) else null }

    /** Asks the running server and remembers the answer, for the time when no server runs. Blocks. */
    fun refresh() {
        // Android 9 brought the setting.
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P || Shizuku.getBinder()?.isBinderAlive != true) return
        val edit = ShizukuSettings.getLocalPreferences().edit()
        runCatching { inTime { usb().let { it.javaClass.getMethod("getScreenUnlockedFunctions").invoke(it) as Long } } }
            .onSuccess { edit.putBoolean(KEY, it != NONE) }
            .onFailure {
                Log.w(AppConstants.TAG, "Cannot read the default USB configuration", it)
                // The answer from before counts on when the server hangs or died meanwhile.
                if (it !is TimeoutException && Shizuku.getBinder()?.isBinderAlive == true) edit.remove(KEY)
            }
        edit.apply()
    }

    /**
     * Sets "No data transfer". The change itself restarts adbd, so a server that dies of it is started again
     * where that works in the background.
     */
    fun turnOff(context: Context) = thread {
        // The death that follows is no crash, neither for the log nor for the watchdog.
        val start = ShizukuStateMachine.startBegins()
        val server = Shizuku.getBinder()
        val changed = runCatching {
            inTime { usb().let { it.javaClass.getMethod("setScreenUnlockedFunctions", Long::class.java).invoke(it, NONE) } }
        }.onFailure { Log.w(AppConstants.TAG, "Cannot change the default USB configuration", it) }.isSuccess
        val end = SystemClock.elapsedRealtime() + SETTLE_MS
        while (changed && server?.isBinderAlive == true && SystemClock.elapsedRealtime() < end) Thread.sleep(200)
        ShizukuStateMachine.startEnded(start)
        if (!changed) return@thread
        ShizukuSettings.getLocalPreferences().edit().putBoolean(KEY, false).apply()
        if (Shizuku.getBinder()?.isBinderAlive != true && ShizukuReceiverStarter.canStartInBackground(context) &&
            // Not after a stop by the user meanwhile.
            ShizukuSettings.getServerExpectedBoot() == ShizukuStateMachine.currentBoot()) ShizukuReceiverStarter.start(context)
    }

    /** A server that hangs never answers. */
    private fun <T> inTime(call: () -> T): T {
        val task = FutureTask(call)
        thread(isDaemon = true) { task.run() }
        return task.get(ANSWER_TIMEOUT_MS, TimeUnit.MILLISECONDS)
    }

    private fun usb(): Any = Class.forName("android.hardware.usb.IUsbManager\$Stub").getMethod("asInterface", IBinder::class.java)
        .invoke(null, ShizukuBinderWrapper(SystemServiceHelper.getSystemService(Context.USB_SERVICE)))!!
}
