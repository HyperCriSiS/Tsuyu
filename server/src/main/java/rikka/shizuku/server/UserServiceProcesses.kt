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
     * Children of a user service inherit the environment but not this command line.
     */
    @JvmStatic
    fun isUserService(cmdline: String, environ: String, managerPackage: String): Boolean {
        if (entries(environ).none { it.startsWith("CLASSPATH=") && it.contains("/$managerPackage-") }) {
            return false
        }
        val args = entries(cmdline)
        return STARTER_CLASS in args || (args.size == 1 && ':' in args[0])
    }

    /** Whether the environment carries the given record token. */
    @JvmStatic
    fun hasToken(environ: String, token: String) =
        "${ServiceStarter.TOKEN_ENV}=$token" in entries(environ)

    private fun read(file: File) = file.inputStream().use { String(it.readBytes()) }

    /**
     * Kills the user service processes that run with the uid of this process:
     * the one started for [token], or all of them when [token] is null.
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
                if (isUserService(read(File(dir, "cmdline")), environ, managerPackage)
                    && (token == null || hasToken(environ, token))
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
