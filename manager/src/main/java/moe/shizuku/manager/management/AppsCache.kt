package moe.shizuku.manager.management

import android.content.Context
import moe.shizuku.manager.ShizukuApplication
import moe.shizuku.manager.ShizukuSettings

/** The apps list of the last successful load, to show it read-only while the service is stopped. */
object AppsCache {

    const val KEY_ENABLED = "apps_while_stopped"
    private const val KEY = "apps_cache"

    /** A file of its own: the settings file is part of backups and device transfers, this list must not be. */
    private val prefs get() = ShizukuApplication.appContext.getSharedPreferences(KEY, Context.MODE_PRIVATE)

    /** One app per line. The label comes last, so it may contain anything but a line break. */
    internal fun encode(apps: List<AppEntry>) = apps.joinToString("\n") {
        "${if (it.granted) 1 else 0}\t${it.packageName}\t${it.sourceDir}\t${it.icon}\t${it.uid}\t${it.lastUsed}\t${it.label.replace('\n', ' ')}"
    }

    internal fun decode(text: String) = text.split('\n').mapNotNull {
        val parts = it.split('\t', limit = 7)
        val icon = parts.getOrNull(3)?.toIntOrNull()
        val uid = parts.getOrNull(4)?.toIntOrNull()
        val lastUsed = parts.getOrNull(5)?.toLongOrNull()
        if (parts.size == 7 && icon != null && uid != null && lastUsed != null)
            AppEntry(parts[1], parts[6], parts[0] == "1", parts[2], icon, uid, lastUsed)
        else null
    }

    /** Nothing is kept while the setting is off. */
    fun save(apps: List<AppEntry>) {
        if (ShizukuSettings.getPreferences().getBoolean(KEY_ENABLED, true)) prefs.edit().putString(KEY, encode(apps)).apply()
    }

    fun load(): List<AppEntry> {
        // The list was in the settings file at first.
        ShizukuSettings.getPreferences().let { if (it.contains(KEY)) it.edit().remove(KEY).apply() }
        return decode(prefs.getString(KEY, "")!!)
    }

    fun clear() = prefs.edit().clear().apply()
}
