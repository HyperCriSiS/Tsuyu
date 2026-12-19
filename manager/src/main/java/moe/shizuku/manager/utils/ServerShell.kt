package moe.shizuku.manager.utils

import android.os.ParcelFileDescriptor
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import moe.shizuku.server.IShizukuService
import rikka.shizuku.Shizuku

/** Runs commands in the running server, with the rights of adb or root. */
object ServerShell {

    private const val TIMEOUT_SECONDS = 3L

    /**
     * The output of the command. Null when no server runs, when the command fails, or when a hung server
     * does not answer in time.
     */
    fun run(vararg command: String): String? {
        val binder = Shizuku.getBinder() ?: return null
        val task = FutureTask {
            val process = IShizukuService.Stub.asInterface(binder).newProcess(arrayOf(*command), null, null)
            val output = ParcelFileDescriptor.AutoCloseInputStream(process.inputStream).bufferedReader().use { it.readText() }
            output.takeIf { process.waitFor() == 0 }
        }
        thread(isDaemon = true) { task.run() }
        return runCatching { task.get(TIMEOUT_SECONDS, TimeUnit.SECONDS) }.getOrNull()
    }
}
