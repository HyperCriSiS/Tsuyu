package rikka.shizuku.server

import android.os.Process
import android.system.Os
import android.util.Log
import java.io.File
import moe.shizuku.starter.ServiceStarter

/**
 * Finds and kills user service processes, including those no record points to anymore.
 */
object UserServiceProcesses {

    private const val STARTER_CLASS = "moe.shizuku.starter.ServiceStarter"

    private fun entries(raw: String) = raw.split('\u0000').filter { it.isNotEmpty() }

    /**
     * Whether the contents of /proc/pid/cmdline and /proc/pid/environ belong to a user service
     * that the starter of [managerPackage] launched. Such a process has the manager APK as its
     * CLASSPATH and either still shows the starter command line or, once app_process has
     * replaced that with the nice name, the single argument "package:suffix".
     * The caller also requires a record token, see [hasToken].
     */
    @JvmStatic
    fun isUserService(cmdline: String, environ: String, managerPackage: String): Boolean {
        if (entries(environ).none { it.startsWith("CLASSPATH=") && it.contains("/$managerPackage-") }) {
            return false
        }
        val args = entries(cmdline)
        return STARTER_CLASS in args || (args.size == 1 && ':' in args[0])
    }

    /** Whether the environment carries the given record token, or any record token when [token] is null. */
    @JvmStatic
    fun hasToken(environ: String, token: String?): Boolean {
        val prefix = "${ServiceStarter.TOKEN_ENV}="
        return entries(environ).any { if (token == null) it.startsWith(prefix) else it == prefix + token }
    }

    private fun read(file: File) = file.inputStream().use { String(it.readBytes()) }

    /**
     * Kills processes that run with the uid of this process. With a [token], everything that
     * carries it: the user service of that record and the children that inherited it. Without,
     * every user service process, which is what a previous server instance left behind.
     */
    @JvmStatic
    fun kill(managerPackage: String, token: String?) {
        val uid = Os.getuid()
        val self = Os.getpid()
        File("/proc").listFiles()?.forEach { dir ->
            val pid = dir.name.toIntOrNull() ?: return@forEach
            if (pid == self) return@forEach
            try {
                if (Os.stat(dir.path).st_uid != uid) return@forEach
                val environ = read(File(dir, "environ"))
                if (hasToken(environ, token)
                    && (token != null || isUserService(read(File(dir, "cmdline")), environ, managerPackage))
                ) {
                    Log.i("ShizukuServer", "kill user service process $pid")
                    Process.killProcess(pid)
                }
            } catch (e: Exception) {
                // The process is gone or not readable, so it is not ours
            }
        }
    }
}
