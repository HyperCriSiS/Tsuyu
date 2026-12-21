package moe.shizuku.manager.authorization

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

/** The built-in templates and the ones the user saved from the scopes dialog. */
object ScopeTemplates {

    const val KEY_NEW_APPS = "new_app_template"
    const val MAX_NAME = 50
    private const val KEY = "scope_templates"
    private const val MAX = 50
    private const val MAX_SERVICES = 32
    private const val MAX_SERVICE_LENGTH = 200
    private const val BUILT_IN_PREFIX = "builtin:"
    private const val USER_PREFIX = "user:"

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
        val name = (json["name"] as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim()
            ?.takeIf { it.isNotEmpty() && it.length <= MAX_NAME } ?: return null
        val scopes = (json["scopes"] as? JsonPrimitive)?.takeIf { !it.isString }?.intOrNull?.takeIf { it in 0..Scopes.ALL } ?: return null
        val services = (json["services"] ?: JsonArray(emptyList())).let { it as? JsonArray }?.takeIf { it.size <= MAX_SERVICES }?.map {
            (it as? JsonPrimitive)?.takeIf { s -> s.isString }?.content?.takeIf { s -> s.isNotBlank() && s.length <= MAX_SERVICE_LENGTH }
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

    /** [templates] with [template] added. One of the same name is replaced; beyond the limit the oldest goes. */
    internal fun withSaved(templates: List<ScopeTemplate>, template: ScopeTemplate) =
        (templates.filter { it.name != template.name } + template).takeLast(MAX)

    fun user(): List<ScopeTemplate> = decode(ShizukuSettings.getPreferences().getString(KEY, null))

    fun save(templates: List<ScopeTemplate>) = ShizukuSettings.getPreferences().edit().putString(KEY, encode(templates)).apply()

    /** What the setting for new apps stores for a template. */
    fun value(builtIn: BuiltIn) = BUILT_IN_PREFIX + builtIn.id
    fun value(template: ScopeTemplate) = USER_PREFIX + template.name

    /** The scopes and services of the template that [value] names, null for none or one that is gone. */
    internal fun resolve(value: String?, user: List<ScopeTemplate>): Pair<Int, List<String>>? = when {
        value == null -> null
        value.startsWith(BUILT_IN_PREFIX) -> BUILT_IN.find { it.id == value.removePrefix(BUILT_IN_PREFIX) }?.let { it.scopes to it.services }
        value.startsWith(USER_PREFIX) -> user.find { it.name == value.removePrefix(USER_PREFIX) }?.let { it.scopes to it.services }
        else -> null
    }

    /** What to store for an app that gets access: the [template], unless the user limited the app before. */
    internal fun forNewApp(current: Pair<Int, List<String>>, template: Pair<Int, List<String>>?) =
        template?.takeIf { current == Scopes.ALL to emptyList<String>() && it != current }

    /**
     * Gives an app that is about to get access the template for new apps. Call it before the grant, so the
     * app never has more than the template. False if the limits could not be stored: then do not grant.
     */
    fun applyToNewApp(uid: Int): Boolean {
        val template = resolve(ShizukuSettings.getPreferences().getString(KEY_NEW_APPS, null), user()) ?: return true
        return runCatching {
            // A server from before the scopes limits nothing.
            val current = UsageInsight.scopes(uid) ?: return true
            forNewApp(current, template)?.let { UsageInsight.setScopes(uid, it.first, it.second) }
        }.isSuccess
    }
}
