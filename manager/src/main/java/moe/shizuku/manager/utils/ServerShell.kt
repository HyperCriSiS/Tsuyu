package moe.shizuku.manager.utils

import android.os.ParcelFileDescriptor
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import moe.shizuku.server.IRemoteProcess
import moe.shizuku.server.IShizukuService
import rikka.shizuku.Shizuku

/** Runs commands in the running server, with the rights of adb or root. */
object ServerShell {

    private const val TIMEOUT_SECONDS = 3L

    /**
     * The output of the command. Null when no server runs, when the command fails, or when a hung server
     * does not answer in time.
     */
    fun run(vararg command: String, timeoutSeconds: Long = TIMEOUT_SECONDS): String? {
        val binder = Shizuku.getBinder() ?: return null
        var started: IRemoteProcess? = null
        val task = FutureTask {
            val process = IShizukuService.Stub.asInterface(binder).newProcess(arrayOf(*command), null, null)
            started = process
            val output = ParcelFileDescriptor.AutoCloseInputStream(process.inputStream).bufferedReader().use { it.readText() }
            output.takeIf { process.waitFor() == 0 }
        }
        thread(isDaemon = true) { task.run() }
        return try {
            task.get(timeoutSeconds, TimeUnit.SECONDS)
        } catch (_: Exception) {
            // A command that hangs would hold its thread and its process. Not waited for: the server may hang itself.
            thread(isDaemon = true) { runCatching { started?.destroy() } }
            null
        }
    }
}
