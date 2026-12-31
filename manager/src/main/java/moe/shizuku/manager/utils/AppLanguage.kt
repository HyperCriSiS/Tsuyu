package moe.shizuku.manager.utils

import android.app.LocaleManager
import android.content.Context
import android.content.res.Configuration
import android.content.res.Resources
import android.os.Build
import android.os.LocaleList
import moe.shizuku.manager.ShizukuSettings
import moe.shizuku.manager.ShizukuSettings.Keys.KEY_LANGUAGE
import java.util.Locale

/**
 * The language chosen in Tsuyu, for all that has no screen, as notifications. From Android 13 on Android itself keeps the
 * choice, which its settings show as well, and gives it to the screens. Before that they get it from LocaleDelegate.
 */
object AppLanguage {

    const val SYSTEM = "SYSTEM"
    private const val KEY_HANDED_OVER = "language_handed_over"

    /** At the start of the process, and before Android 13 after each change of the configuration, which resets it. */
    fun init(context: Context) {
        val prefs = ShizukuSettings.getPreferences()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            // Once: a later choice in the settings of Android counts more than the one stored here.
            if (prefs.getBoolean(KEY_HANDED_OVER, false)) return
            prefs.edit().putBoolean(KEY_HANDED_OVER, true).apply()
        }
        prefs.getString(KEY_LANGUAGE, null)?.let { if (localeOf(it) != null) set(context, it) }
    }

    fun set(context: Context, tag: String?) {
        val locale = localeOf(tag)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            context.getSystemService(LocaleManager::class.java).applicationLocales =
                if (locale == null) LocaleList.getEmptyLocaleList() else LocaleList(locale)
        } else {
            // Services and receivers have the resources of the application.
            val resources = context.applicationContext.resources
            val config = Configuration(resources.configuration)
            config.setLocales(if (locale == null) Resources.getSystem().configuration.locales else LocaleList(locale))
            @Suppress("DEPRECATION")
            resources.updateConfiguration(config, resources.displayMetrics)
        }
    }

    /** What Android has as the choice, as one of [tags]. Null before Android 13. */
    fun fromAndroid(context: Context, tags: List<String>): String? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return null
        val locales = context.getSystemService(LocaleManager::class.java).applicationLocales
        return if (locales.isEmpty) SYSTEM else bestTag(locales[0], tags)
    }

    private fun localeOf(tag: String?) = if (tag.isNullOrEmpty() || tag == SYSTEM) null else Locale.forLanguageTag(tag)

    internal fun bestTag(locale: Locale, tags: List<String>): String =
        tags.find { it == locale.toLanguageTag() }
            ?: tags.find { it != SYSTEM && Locale.forLanguageTag(it).language == locale.language }
            ?: SYSTEM
}
