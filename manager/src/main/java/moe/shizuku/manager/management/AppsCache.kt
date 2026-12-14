package moe.shizuku.manager.management

import moe.shizuku.manager.ShizukuSettings

/** The apps list of the last successful load, to show it read-only while the service is stopped. */
object AppsCache {

    const val KEY_ENABLED = "apps_while_stopped"
    private const val KEY = "apps_cache"

    private val prefs get() = ShizukuSettings.getPreferences()

    /** One app per line. The label comes last, so it may contain anything but a line break. */
    internal fun encode(apps: List<AppEntry>) = apps.joinToString("\n") {
        "${if (it.granted) 1 else 0}\t${it.packageName}\t${it.label.replace('\n', ' ')}"
    }

    internal fun decode(text: String) = text.split('\n').mapNotNull {
        val parts = it.split('\t', limit = 3)
        if (parts.size == 3) AppEntry(parts[1], parts[2], parts[0] == "1") else null
    }

    /** Nothing is kept while the setting is off. */
    fun save(apps: List<AppEntry>) {
        if (prefs.getBoolean(KEY_ENABLED, true)) prefs.edit().putString(KEY, encode(apps)).apply()
        else prefs.edit().remove(KEY).apply()
    }

    fun load() = if (prefs.getBoolean(KEY_ENABLED, true)) decode(prefs.getString(KEY, "")!!) else emptyList()
}
