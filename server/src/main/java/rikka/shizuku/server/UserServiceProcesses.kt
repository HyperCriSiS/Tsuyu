package rikka.shizuku.server

import android.os.Process
import android.system.Os
import android.util.Log
import java.io.File
import java.util.function.IntPredicate
import moe.shizuku.starter.ServiceStarter
import rikka.rish.ClientEnv

/**
 * Finds and kills user service processes, including those no record points to anymore, and the processes that
 * apps started through the server.
 */
object UserServiceProcesses {

    private const val STARTER_CLASS = "moe.shizuku.starter.ServiceStarter"

    private fun entries(raw: String) = raw.split('\u0000').filter { it.isNotEmpty() }

    /**
     * Whether the contents of /proc/pid/cmdline and /proc/pid/environ belong to a user service
     * that the starter of [managerPackage] launched. Such a process has the manager APK as its
     * CLASSPATH and either still shows the starter command line or, once app_process has
     * replaced that with the nice name, the single argument "package:suffix".
     * The caller also requires a record id, see [hasToken].
     */
    @JvmStatic
    fun isUserService(cmdline: String, environ: String, managerPackage: String): Boolean {
        if (entries(environ).none { it.startsWith("CLASSPATH=") && it.contains("/$managerPackage-") }) {
            return false
        }
        val args = entries(cmdline)
        return STARTER_CLASS in args || (args.size == 1 && ':' in args[0])
    }

    /** Whether the environment carries the given record id, or any record id when [token] is null. */
    @JvmStatic
    fun hasToken(environ: String, token: String?): Boolean {
        val prefix = "${ServiceStarter.TOKEN_ENV}="
        return entries(environ).any { if (token == null) it.startsWith(prefix) else it == prefix + token }
    }

    /** The UID of the app that started a process with this environment, or a parent of it. Null for all other processes. */
    @JvmStatic
    fun clientUid(environ: String): Int? =
        entries(environ).firstOrNull { it.startsWith("${ClientEnv.UID}=") }?.substringAfter('=')?.toIntOrNull()

    private fun read(file: File) = file.inputStream().use { String(it.readBytes()) }

    /**
     * Kills processes that run with the uid of this process. With a [token], everything that
     * carries it: the user service of that record and the children that inherited it. Without,
     * every user service process, which is what a previous server instance left behind.
     */
    @JvmStatic
    fun kill(managerPackage: String, token: String?) {
        kill("user service") { dir, environ ->
            hasToken(environ, token)
                && (token != null || isUserService(read(File(dir, "cmdline")), environ, managerPackage))
        }
    }

    /**
     * Kills the shells and commands of an app that lost access, with everything they started. The end of the
     * app alone only asks the process it started itself to end. A process that took the mark out of its
     * environment is not found.
     */
    @JvmStatic
    fun killClient(clientUid: Int) = killClients { it == clientUid }

    /** The same for each app that [ended] accepts. */
    @JvmStatic
    fun killClients(ended: IntPredicate) {
        // What a process starts while its turn has not come is found by the next pass.
        repeat(3) { if (!kill("client", anyUid = true) { _, environ -> clientUid(environ)?.let(ended::test) == true }) return }
    }

    /**
     * @param anyUid also processes that gave up the root rights of this one. Without root, others can't be read
     * @return whether anything matched
     */
    private fun kill(what: String, anyUid: Boolean = false, matches: (dir: File, environ: String) -> Boolean): Boolean {
        var found = false
        val uid = Os.getuid()
        val self = Os.getpid()
        File("/proc").listFiles()?.forEach { dir ->
            val pid = dir.name.toIntOrNull() ?: return@forEach
            if (pid == self) return@forEach
            try {
                if (!(anyUid && uid == 0) && Os.stat(dir.path).st_uid != uid) return@forEach
                if (matches(dir, read(File(dir, "environ")))) {
                    Log.i("ShizukuServer", "kill $what process $pid")
                    Process.killProcess(pid)
                    found = true
                }
            } catch (e: Exception) {
                // The process is gone or not readable, so it is not ours
            }
        }
        return found
    }
}
