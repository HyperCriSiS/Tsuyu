package moe.shizuku.manager.authorization

import android.content.Context
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import moe.shizuku.manager.R
import moe.shizuku.manager.ShizukuSettings
import moe.shizuku.manager.utils.UsageInsight
import rikka.shizuku.TsuyuConstants
import rikka.shizuku.server.Scopes

/** A named choice of scopes and system services (empty for all) that the user made. */
data class ScopeTemplate(val name: String, val scopes: Int, val services: List<String> = emptyList())

/** The built-in templates and the ones the user made in the templates dialog. */
object ScopeTemplates {

    const val KEY_NEW_APPS = "new_app_template"
    const val MAX_NAME = 50
    private const val KEY = "scope_templates"
    private const val KEY_KNOWN = "known_apps"
    const val MAX = 50
    private const val BUILT_IN_PREFIX = "builtin:"
    internal const val USER_PREFIX = "user:"

    /** Fixed: [id] is stored by the setting for new apps and never changes. */
    class BuiltIn(val id: String, val title: Int, val scopes: Int, val services: List<String> = emptyList())

    val BUILT_IN = listOf(
        BuiltIn("everything", R.string.scope_template_everything, Scopes.ALL),
        BuiltIn("no_shell", R.string.scope_template_no_shell,
            Scopes.ALL and (TsuyuConstants.SCOPE_SHELL or TsuyuConstants.SCOPE_USER_SERVICE).inv()),
        // The calls of the Tsuyu API need only their own scope. Apps made for Shizuku do the same through the
        // system services, so these are allowed, but only the ones that manage apps.
        BuiltIn("app_management", R.string.scope_template_app_management,
            TsuyuConstants.SCOPE_BINDER or TsuyuConstants.SCOPE_PACKAGES or TsuyuConstants.SCOPE_INSTALL or
                TsuyuConstants.SCOPE_APP_OPS or TsuyuConstants.SCOPE_PERMISSIONS or TsuyuConstants.SCOPE_EVENT_PACKAGES,
            listOf(
                "android.app.IActivityManager",
                "android.content.pm.IPackageInstaller",
                "android.content.pm.IPackageInstallerSession",
                "android.content.pm.IPackageManager",
                "android.permission.IPermissionManager",
                "com.android.internal.app.IAppOpsService",
            )),
    )

    fun toJson(templates: List<ScopeTemplate>): JsonArray = buildJsonArray {
        templates.forEach { template ->
            addJsonObject {
                put("name", template.name)
                put("scopes", template.scopes)
                putJsonArray("services") { template.services.forEach { add(it) } }
            }
        }
    }

    private fun template(json: JsonElement): ScopeTemplate? {
        if (json !is JsonObject) return null
        val name = (json["name"] as? JsonPrimitive)?.takeIf { it.isString }?.content?.let(::sanitizeLabel)
            ?.takeIf { it.isNotEmpty() && it.length <= MAX_NAME } ?: return null
        val scopes = (json["scopes"] as? JsonPrimitive)?.takeIf { !it.isString }?.intOrNull?.takeIf { it in 0..Scopes.ALL } ?: return null
        val services = (json["services"] ?: JsonArray(emptyList())).let { it as? JsonArray }?.takeIf { it.size <= Scopes.MAX_SERVICES }?.map {
            (it as? JsonPrimitive)?.takeIf { s -> s.isString }?.content?.takeIf { s -> s.isNotBlank() && s.length <= Scopes.MAX_SERVICE_LENGTH }
                ?: return null
        } ?: return null
        return ScopeTemplate(name, scopes, services)
    }

    /** Untrusted input, as it also comes from a backup file: whatever does not fit is left out. */
    fun fromJson(json: JsonElement?): List<ScopeTemplate> =
        (json as? JsonArray).orEmpty().mapNotNull(::template).distinctBy { it.name }.take(MAX)

    internal fun encode(templates: List<ScopeTemplate>) = toJson(templates).toString()

    internal fun decode(text: String?): List<ScopeTemplate> =
        fromJson(text?.let { runCatching { Json.parseToJsonElement(it) }.getOrNull() })

    /** Whether there is no room for a new one. Nothing is dropped to make room. */
    fun isFull(templates: List<ScopeTemplate>) = templates.size >= MAX

    /** [templates] with [template] added. One of the same name is replaced. */
    internal fun withSaved(templates: List<ScopeTemplate>, template: ScopeTemplate) =
        templates.filter { it.name != template.name } + template

    /**
     * [templates] with [template] in the place of the one named [old], or added if there is none. Another one of
     * the new name is replaced.
     */
    internal fun withEdited(templates: List<ScopeTemplate>, old: String?, template: ScopeTemplate): List<ScopeTemplate> {
        val index = templates.indexOfFirst { it.name == old }
        return if (index < 0) withSaved(templates, template)
        else templates.mapIndexedNotNull { i, it -> if (i == index) template else it.takeIf { it.name != template.name } }
    }

    /** A typed or pasted name on one line. */
    internal fun cleanName(typed: String) = sanitizeLabel(typed)

    /**
     * Whether another template than the one named [old], which is being changed, has this [name] or one that
     * only differs by case. The [builtIn] names count too. A name that is not changed stays valid.
     */
    internal fun nameTaken(templates: List<ScopeTemplate>, old: String?, name: String, builtIn: List<String>) =
        name != old && (templates.map { it.name } - setOfNotNull(old) + builtIn).any { it.equals(name, ignoreCase = true) }

    fun user(): List<ScopeTemplate> = decode(ShizukuSettings.getPreferences().getString(KEY, null))

    fun save(templates: List<ScopeTemplate>) = ShizukuSettings.getPreferences().edit().putString(KEY, encode(templates)).apply()

    /** What the setting for new apps stores for a template. */
    fun value(builtIn: BuiltIn) = BUILT_IN_PREFIX + builtIn.id
    fun value(template: ScopeTemplate) = USER_PREFIX + template.name

    /** The scopes and services of the template that [value] names, null for none or one that is gone. */
    internal fun resolve(value: String?, user: List<ScopeTemplate>): Pair<Int, List<String>>? = when {
        value == null -> null
        value.startsWith(BUILT_IN_PREFIX) -> BUILT_IN.find { it.id == value.removePrefix(BUILT_IN_PREFIX) }?.let { it.scopes to it.services }
        value.startsWith(USER_PREFIX) -> user.find { it.name == sanitizeLabel(value.removePrefix(USER_PREFIX)) }?.let { it.scopes to it.services }
        else -> null
    }

    /** The name of the template that [value] names as the user reads it, null for none. */
    fun title(context: Context, value: String?): String? = when {
        value == null -> null
        value.startsWith(BUILT_IN_PREFIX) -> BUILT_IN.find { it.id == value.removePrefix(BUILT_IN_PREFIX) }?.let { context.getString(it.title) }
        value.startsWith(USER_PREFIX) -> sanitizeLabel(value.removePrefix(USER_PREFIX))
        else -> null
    }

    /** Whether the template of this name is the one for new apps. */
    fun isForNewApps(name: String) = ShizukuSettings.getPreferences().getString(KEY_NEW_APPS, null)
        ?.takeIf { it.startsWith(USER_PREFIX) }?.let { sanitizeLabel(it.removePrefix(USER_PREFIX)) } == name

    /** Saves [template] over the one named [old], null for a new one. The setting for new apps follows a new name. */
    fun store(old: String?, template: ScopeTemplate) {
        val forNewApps = old != null && isForNewApps(old)
        save(withEdited(user(), old, template))
        if (forNewApps) ShizukuSettings.getPreferences().edit().putString(KEY_NEW_APPS, value(template)).apply()
    }

    /** Deletes a template of the user. If it was the one for new apps, that setting goes off, which this returns. */
    fun delete(template: ScopeTemplate): Boolean {
        save(user() - template)
        return isForNewApps(template.name).also { if (it) ShizukuSettings.getPreferences().edit().remove(KEY_NEW_APPS).apply() }
    }

    internal fun knownKey(packageName: String, uid: Int) = "$packageName:$uid"

    /**
     * Remembers apps that had access or whose scopes the user set: they are not new anymore. All scopes are
     * stored like no limit at all, so the scopes alone can't tell an app the user chose everything for from
     * a new one. A reinstalled app mostly has another UID. Where it keeps the old one, as in a work profile, the
     * server has no entry for it, see [applyToNewApp].
     */
    @Synchronized
    fun markKnown(keys: Collection<String>) {
        val prefs = ShizukuSettings.getPreferences()
        val known = prefs.getStringSet(KEY_KNOWN, emptySet())!!
        if (!known.containsAll(keys)) prefs.edit().putStringSet(KEY_KNOWN, known + keys).apply()
    }

    fun markKnown(packageName: String, uid: Int) = markKnown(listOf(knownKey(packageName, uid)))

    /** Marks the apps that have access now. Run when the setting is turned on, so that only later apps are new. Asks the server, so not on the main thread. */
    fun markAllowedKnown() {
        runCatching {
            markKnown(AuthorizationManager.getPackages().mapNotNull { pi ->
                val uid = pi.applicationInfo?.uid ?: return@mapNotNull null
                knownKey(pi.packageName, uid).takeIf { AuthorizationManager.state(pi.packageName, uid).on }
            })
        }
    }

    /** What to store for an app that gets access: the [template], but only for an app that is not [known]. */
    internal fun forNewApp(known: Boolean, current: Pair<Int, List<String>>, template: Pair<Int, List<String>>?) =
        template?.takeIf { !known && it != current }

    /**
     * Gives an app that is about to get access the template for new apps. Call it before the grant, so the
     * app never has more than the template, and so that the server ends nothing the app runs. False if the
     * limits could not be stored: then do not grant.
     */
    fun applyToNewApp(packageName: String, uid: Int): Boolean {
        val prefs = ShizukuSettings.getPreferences()
        val template = resolve(prefs.getString(KEY_NEW_APPS, null), user()) ?: return true
        return runCatching {
            val known = knownKey(packageName, uid) in prefs.getStringSet(KEY_KNOWN, emptySet())!! && UsageInsight.hasEntry(uid)
            // A server from before the scopes limits nothing.
            val current = UsageInsight.scopes(uid) ?: return true
            forNewApp(known, current, template)?.let { UsageInsight.setScopes(uid, it.first, it.second) }
        }.isSuccess
    }
}
