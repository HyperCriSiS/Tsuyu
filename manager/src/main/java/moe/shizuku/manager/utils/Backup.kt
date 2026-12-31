package moe.shizuku.manager.utils

import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.content.pm.Signature
import android.net.Uri
import android.os.Build
import android.provider.DocumentsContract
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import moe.shizuku.manager.ShizukuSettings
import moe.shizuku.manager.authorization.AuthorizationManager
import moe.shizuku.manager.authorization.ScopeTemplate
import moe.shizuku.manager.authorization.ScopeTemplates
import moe.shizuku.manager.authorization.sanitizeLabel
import rikka.shizuku.server.Scopes
import java.io.IOException
import java.security.MessageDigest
import java.text.DateFormat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Backups of the settings and of the permanent grants as JSON files in a folder the user chose. The format
 * is described in docs/backup-format.md. A file is untrusted input: whatever does not fit is left out.
 */
object Backup {

    const val FORMAT = 1
    /** Days between automatic backups: 0 for off, [CUSTOM] for the days in [KEY_INTERVAL_CUSTOM]. */
    const val KEY_INTERVAL = "backup_interval"
    const val KEY_INTERVAL_CUSTOM = "backup_interval_custom"
    const val KEY_KEEP = "backup_keep"
    const val CUSTOM = -1
    const val MAX_DAYS = 365

    // Backups made before 14.2.1 carry the package name. They are still found, sorted and pruned.
    private val NAME = Regex("""Tsuyu-Backup-\d{4}\.\d{2}\.\d{2}-\d{2}\.\d{2}\.\d{2}\.json|moe\.shizuku\.privileged\.api\.backup-\d{8}-\d{6}\.json""")
    private const val KEY_FOLDER = "folder"
    private const val KEY_LAST_FILE = "last_file"
    private const val KEY_OFFERED = "backup_restore_offered"
    private const val KEY_RESTORED = "backup_restored_file"
    private const val MAX_SIZE = 1 shl 22
    private const val MAX_GRANTS = 1000
    private const val MAX_SIGNERS = 32
    private const val MAX_TEXT = 200
    private val PACKAGE = Regex("""[A-Za-z][A-Za-z0-9_]*(\.[A-Za-z][A-Za-z0-9_]*)+""")
    private val DIGEST = Regex("[0-9a-f]{64}")

    // The settings a backup carries. Everything else in the file is state of this device.
    private val BOOLEANS = setOf(
        "start_on_boot", "remind_after_boot", "restart_after_update", "watchdog", "liveness_probe", "liveness_screen_off", "start_on_app",
        "tcp_mode", "adb_root", "keep_wireless_debugging", "trusted_wifi_only", "auto_disable_usb_debugging",
        "confirm_grants", "app_lock", "block_requests", "usage_indicator", "access_log", "black_night_theme", "use_system_color", "apps_while_stopped",
        "apps_search", "update_background", "update_auto_install", "activity_log", "announce_state", "legacy_pairing",
        "whats_new",
    )
    private val INTS = setOf(
        "boot_mode", "idle_stop", "revoke_unused", "night_mode", "update_mode", "update_interval", "update_interval_custom",
        KEY_INTERVAL, KEY_INTERVAL_CUSTOM, KEY_KEEP, "liveness_interval", "liveness_interval_custom",
    )
    private val STRINGS = setOf("tcp_port", "language", "gold_style", ScopeTemplates.KEY_NEW_APPS)
    private val SETS = setOf("start_on_app_packages", "trusted_networks")

    /**
     * The settings that guard the access, show what apps do with it, open the device to the network, decide about
     * updates, or say when the service runs and who hears of it. A restore names those it changes.
     */
    internal val SECURITY = setOf(
        "confirm_grants", "app_lock", "block_requests", "access_log", "revoke_unused", "trusted_wifi_only", "trusted_networks",
        "tcp_mode", "adb_root", "keep_wireless_debugging", "auto_disable_usb_debugging", ScopeTemplates.KEY_NEW_APPS,
        "usage_indicator", "activity_log", "update_mode", "update_auto_install",
        "idle_stop", "announce_state", "start_on_app", "start_on_app_packages",
    )

    // What counts while a setting was never changed. TCP mode, the log and the search for updates start turned on.
    private fun default(key: String, value: Any): Any = when (value) {
        is Boolean -> key == "tcp_mode" || key == "activity_log"
        is Int -> if (key == "update_mode") ShizukuSettings.UpdateMode.STABLE else 0
        is String -> ""
        else -> emptySet<String>()
    }

    /**
     * The [SECURITY] settings of a [backup] that differ from the [current] ones, with the values a restore
     * gives them. A backup file can be changed by other apps, so the user must see these before confirming.
     */
    internal fun securityChanges(backup: Map<String, Any>, current: Map<String, *>): Map<String, Any> =
        backup.filter { (key, value) -> key in SECURITY && value != (current[key] ?: default(key, value)) }

    data class Grant(val packageName: String, val userId: Int, val scopes: Int, val services: List<String>, val signers: List<String>)

    /** [settings] holds Boolean, Int, String and Set<String> values. [templates] is null for a backup from before them. */
    data class Data(
        val appVersion: String, val created: Long, val settings: Map<String, Any>, val grants: List<Grant>,
        val templates: List<ScopeTemplate>? = null,
    )

    /** The settings that the settings screen hides on this device, because they do nothing on it. */
    internal fun missingHere(wirelessDebugging: Boolean, sdk: Int, adbRoot: Boolean): Set<String> =
        setOfNotNull("tcp_mode".takeIf { !wirelessDebugging }, "adb_root".takeIf { !adbRoot }) +
            if (sdk < Build.VERSION_CODES.R) setOf("confirm_grants", "app_lock") else emptySet()

    /** What a restore would do: the grants whose app is installed with a signer of the backup, and the others. */
    class Plan(val data: Data, val restore: List<Pair<Grant, Int>>, val skipped: List<Grant>)

    /** Whether a restore of the [backup] templates changes the saved ones. A backup from before them changes nothing. */
    internal fun replacesTemplates(backup: List<ScopeTemplate>?, current: List<ScopeTemplate>) = backup != null && backup != current

    /** The names of the saved templates that are gone after a restore. */
    internal fun deletedTemplates(backup: List<ScopeTemplate>?, current: List<ScopeTemplate>): Set<String> =
        if (backup == null) emptySet() else current.map { it.name }.toSet() - backup.map { it.name }.toSet()

    /**
     * The template for new apps after a restore: that of the [backup], else the [current] one, but only if it is there
     * then. Empty for none: new apps get everything, so the user has to see it before.
     */
    internal fun newAppTemplate(backup: Data, current: String?, templates: List<ScopeTemplate>): String =
        listOf(backup.settings[ScopeTemplates.KEY_NEW_APPS] as String?, current)
            .firstOrNull { it == "" || ScopeTemplates.resolve(it, backup.templates ?: templates) != null }.orEmpty()

    internal fun isSetting(key: String) = key in BOOLEANS || key in INTS || key in STRINGS || key in SETS

    // The value as the backup keeps it, null if the key is no setting or the value has the wrong type or is out of range.
    private fun setting(key: String, value: Any?): Any? = when {
        key in BOOLEANS -> value as? Boolean
        key == UsageInsight.KEY_REVOKE_UNUSED -> (value as? Int)?.takeIf { it >= 0 }
        key in INTS -> value as? Int
        key == ShizukuSettings.Keys.KEY_TCP_PORT -> (value as? String)?.takeIf { it.toIntOrNull() in 1..65535 }
        key == ScopeTemplates.KEY_NEW_APPS -> (value as? String)?.takeIf { it.length <= MAX_TEXT }?.let {
            // The name is shown, and a saved template never has one that is not clean.
            if (it.startsWith(ScopeTemplates.USER_PREFIX)) ScopeTemplates.USER_PREFIX + sanitizeLabel(it.removePrefix(ScopeTemplates.USER_PREFIX)) else it
        }
        key in STRINGS -> (value as? String)?.takeIf { it.length <= MAX_TEXT }
        key in SETS -> (value as? Collection<*>)?.takeIf { set -> set.size <= MAX_GRANTS && set.all { it is String && it.length <= MAX_TEXT } }
            ?.map { it as String }?.toSet()
        else -> null
    }

    internal fun settings(all: Map<String, *>): Map<String, Any> =
        all.mapNotNull { (key, value) -> setting(key, value)?.let { key to it } }.toMap()

    internal fun fileName(time: Long): String = "Tsuyu-Backup-" + SimpleDateFormat("yyyy.MM.dd-HH.mm.ss", Locale.US).format(Date(time)) + ".json"

    /** The time a backup was made, from its name in either form: the digits are the same. */
    private fun stamp(name: String) = name.filter(Char::isDigit)

    /** Date and time of the backup, as the user reads them. The file name if it holds none. */
    internal fun label(name: String, locale: Locale = Locale.getDefault()): String =
        runCatching { SimpleDateFormat("yyyyMMddHHmmss", Locale.US).parse(stamp(name)) }.getOrNull()
            ?.let { DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.MEDIUM, locale).format(it) } ?: name

    /** Which of the files in the folder go so that the [keep] newest backups stay. Files of others are never named. */
    internal fun toDelete(names: Collection<String>, keep: Int, written: String? = null, restored: String? = null): List<String> =
        // The backup just [written] stays even if the clock went back and older names look newer. So does the one that was
        // [restored] last: an app that was missing gets its access only from there.
        names.filter(NAME::matches).sortedByDescending(::stamp).drop(keep.coerceAtLeast(1)) - setOfNotNull(written, restored)

    /** An app gets a grant back only if every certificate it is signed with now was in the backup. */
    internal fun signersMatch(backup: Collection<String>, current: Collection<String>) =
        current.isNotEmpty() && backup.containsAll(current)

    internal fun encode(data: Data): String = Json { prettyPrint = true }.encodeToString(JsonElement.serializer(), buildJsonObject {
        put("format", FORMAT)
        put("app_version", data.appVersion)
        put("created", data.created)
        putJsonObject("settings") {
            data.settings.forEach { (key, value) ->
                when (value) {
                    is Boolean -> put(key, value)
                    is Int -> put(key, value)
                    is String -> put(key, value)
                    is Set<*> -> putJsonArray(key) { value.forEach { add(it as String) } }
                }
            }
        }
        putJsonArray("grants") {
            data.grants.forEach { grant ->
                addJsonObject {
                    put("package", grant.packageName)
                    put("user", grant.userId)
                    put("scopes", grant.scopes)
                    putJsonArray("services") { grant.services.forEach { add(it) } }
                    putJsonArray("signers") { grant.signers.forEach { add(it) } }
                }
            }
        }
        data.templates?.let { put("templates", ScopeTemplates.toJson(it)) }
    })

    private fun JsonElement?.text(max: Int = MAX_TEXT) = (this as? JsonPrimitive)?.takeIf { it.isString }?.content?.takeIf { it.length <= max }
    private fun JsonElement?.number() = (this as? JsonPrimitive)?.takeIf { !it.isString }
    private fun JsonElement?.texts(max: Int): List<String>? =
        (this as? JsonArray)?.takeIf { it.size <= max }?.map { it.text() ?: return null }

    /** @param old whether the backup may be from before the newest scopes, see [Scopes.fromBackup] */
    private fun grant(json: JsonElement, old: Boolean): Grant? {
        if (json !is JsonObject) return null
        return Grant(
            json["package"].text()?.takeIf(PACKAGE::matches) ?: return null,
            json["user"].number()?.intOrNull?.takeIf { it >= 0 } ?: return null,
            json["scopes"].number()?.intOrNull?.takeIf { it in 0..Scopes.ALL }?.let { if (old) Scopes.fromBackup(it) else it } ?: return null,
            json["services"].texts(Scopes.MAX_SERVICES)?.takeIf { list -> list.none { it.isBlank() } } ?: return null,
            json["signers"].texts(MAX_SIGNERS)?.takeIf { list -> list.isNotEmpty() && list.all(DIGEST::matches) } ?: return null,
        )
    }

    /** Null for what is no backup of this format. Unknown keys and entries that do not fit are left out. */
    internal fun decode(text: String): Data? {
        if (text.length > MAX_SIZE) return null
        val root = runCatching { Json.parseToJsonElement(text) }.getOrNull() as? JsonObject ?: return null
        if (root["format"].number()?.intOrNull != FORMAT) return null
        val settings = (root["settings"] as? JsonObject).orEmpty().mapNotNull { (key, json) ->
            val value: Any? = when (json) {
                is JsonArray -> json.texts(MAX_GRANTS)
                is JsonPrimitive -> if (json.isString) json.content else json.booleanOrNull ?: json.intOrNull
                else -> null
            }
            setting(key, value)?.let { key to it }
        }.toMap()
        // The templates are newer than the newest scopes. With them in the file, the user took away what is missing.
        val old = "templates" !in root
        val grants = (root["grants"] as? JsonArray).orEmpty().take(MAX_GRANTS).mapNotNull { grant(it, old) }
            .distinctBy { it.packageName to it.userId }
        val templates = (root["templates"] as? JsonArray)?.let(ScopeTemplates::fromJson)
        return Data(root["app_version"].text().orEmpty(), root["created"].number()?.longOrNull ?: 0, settings, grants, templates)
    }

    private val pointer get() = ShizukuSettings.getBackupPointer()
    private val prefs get() = ShizukuSettings.getPreferences()

    fun folder(): Uri? = pointer.getString(KEY_FOLDER, null)?.let(Uri::parse)

    /** The folder as the document that a folder picker opens in. */
    fun folderDocument(): Uri? = folder()?.let { runCatching { DocumentsContract.buildDocumentUriUsingTree(it, DocumentsContract.getTreeDocumentId(it)) }.getOrNull() }

    fun lastFile(): String? = pointer.getString(KEY_LAST_FILE, null)

    /** False after a reinstall or on a new device: Android's backup brings the folder back, but not the access to it. */
    fun hasAccess(context: Context): Boolean {
        val folder = folder() ?: return false
        return context.contentResolver.persistedUriPermissions.any { it.uri == folder && it.isReadPermission && it.isWritePermission }
    }

    fun setFolder(context: Context, uri: Uri) {
        val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        folder()?.takeIf { it != uri }?.let { runCatching { context.contentResolver.releasePersistableUriPermission(it, flags) } }
        context.contentResolver.takePersistableUriPermission(uri, flags)
        pointer.edit().putString(KEY_FOLDER, uri.toString()).apply()
    }

    /** True once if a folder is known that this app may no longer use, which is when a restore is offered. */
    fun takeRestoreOffer(context: Context): Boolean {
        val local = ShizukuSettings.getLocalPreferences()
        if (folder() == null || hasAccess(context) || local.getBoolean(KEY_OFFERED, false)) return false
        local.edit().putBoolean(KEY_OFFERED, true).apply()
        return true
    }

    /**
     * Turns the automatic backup off when the app may not use the folder and the user was already asked for it. Until
     * then it stays on, because with the folder it goes on by itself.
     */
    fun stopWithoutFolder(context: Context) {
        if (ShizukuSettings.getLocalPreferences().getBoolean(KEY_OFFERED, false) && !hasAccess(context)) {
            prefs.edit().putInt(KEY_INTERVAL, 0).apply()
        }
    }

    fun intervalDays(): Int {
        val value = prefs.getInt(KEY_INTERVAL, 0)
        return if (value == CUSTOM) customDays() else value.coerceIn(0, MAX_DAYS)
    }

    fun customDays(): Int = prefs.getInt(KEY_INTERVAL_CUSTOM, 7).coerceIn(1, MAX_DAYS)

    /** The backups in the folder, newest first. */
    fun files(context: Context): List<Pair<String, Uri>> {
        val tree = folder() ?: return emptyList()
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
        val columns = arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME)
        val files = ArrayList<Pair<String, Uri>>()
        context.contentResolver.query(children, columns, null, null, null)?.use { cursor ->
            while (cursor.moveToNext()) {
                val name = cursor.getString(1) ?: continue
                if (NAME.matches(name)) files += name to DocumentsContract.buildDocumentUriUsingTree(tree, cursor.getString(0))
            }
        }
        return files.sortedByDescending { stamp(it.first) }
    }

    @Suppress("DEPRECATION")
    internal fun signers(pi: PackageInfo): List<String> {
        val signatures = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) pi.signingInfo?.apkContentsSigners else pi.signatures
        return signatures.orEmpty().map(::digest)
    }

    internal fun digest(signature: Signature) =
        MessageDigest.getInstance("SHA-256").digest(signature.toByteArray()).joinToString("") { "%02x".format(it) }

    @Suppress("DEPRECATION")
    internal fun packageInfo(packageName: String, userId: Int): PackageInfo? {
        val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) PackageManager.GET_SIGNING_CERTIFICATES else PackageManager.GET_SIGNATURES
        return ShizukuSystemApis.getPackageInfo(packageName, flags.toLong(), userId)
    }

    // Needs the running server, which knows the grants. Timed grants are not "granted" and stay out.
    private fun collect(context: Context): Data {
        val grants = AuthorizationManager.getPackages().mapNotNull { pi ->
            val uid = pi.applicationInfo?.uid ?: return@mapNotNull null
            if (!AuthorizationManager.granted(pi.packageName, uid)) return@mapNotNull null
            val userId = uid / 100000
            // Without the signers the grant could not be restored safely.
            val signers = packageInfo(pi.packageName, userId)?.let(::signers)?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
            val (scopes, services) = UsageInsight.scopes(uid) ?: (Scopes.ALL to emptyList())
            Grant(pi.packageName, userId, scopes, services, signers)
        }
        val version = context.packageManager.getPackageInfo(context.packageName, 0).versionName.orEmpty()
        return Data(version, System.currentTimeMillis(), settings(prefs.all), grants, ScopeTemplates.user())
    }

    /**
     * Writes a backup into the folder and removes the oldest ones beyond "Keep backups". Returns the file name.
     * Never in the middle of [apply], when only a part of the settings and grants is there.
     */
    @Synchronized
    fun write(context: Context): String {
        val resolver = context.contentResolver
        val tree = folder() ?: throw IOException("no folder")
        val text = encode(collect(context))
        val name = fileName(System.currentTimeMillis())
        val parent = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
        val file = DocumentsContract.createDocument(resolver, parent, "application/json", name) ?: throw IOException("not created")
        try {
            (resolver.openOutputStream(file) ?: throw IOException("not opened")).use { it.write(text.toByteArray()) }
        } catch (e: Exception) {
            // It would count as the newest backup, and good ones would be deleted for it.
            runCatching { DocumentsContract.deleteDocument(resolver, file) }
            throw e
        }
        pointer.edit().putString(KEY_LAST_FILE, name).apply()
        val files = files(context)
        // Android may run the work twice in a row, so the file of the last restore stays for good, not just the first time.
        val restored = ShizukuSettings.getLocalPreferences().getString(KEY_RESTORED, null)
        val delete = toDelete(files.map { it.first }, prefs.getInt(KEY_KEEP, 5), name, restored)
        files.filter { it.first in delete }.forEach { runCatching { DocumentsContract.deleteDocument(resolver, it.second) } }
        return name
    }

    fun read(context: Context, file: Uri): Data? {
        val bytes = ByteArray(MAX_SIZE + 1)
        var size = 0
        context.contentResolver.openInputStream(file)?.use { input ->
            while (size < bytes.size) {
                val read = input.read(bytes, size, bytes.size - size)
                if (read < 0) break
                size += read
            }
        } ?: return null
        return if (size > MAX_SIZE) null else decode(String(bytes, 0, size))
    }

    /**
     * Checks every grant of [backup] against the apps that are installed now, and the template for new apps against the
     * templates there are afterwards. Leaves out the settings this device does not have, or the user would be promised
     * something that does not come. Needs the running server.
     */
    fun plan(context: Context, backup: Data): Plan {
        val template = newAppTemplate(backup, prefs.getString(ScopeTemplates.KEY_NEW_APPS, null), ScopeTemplates.user())
        val data = backup.copy(settings = backup.settings - missingHere(EnvironmentUtils.isTlsSupported(), Build.VERSION.SDK_INT, EnvironmentUtils.isAdbRootSupported()) +
            (ScopeTemplates.KEY_NEW_APPS to template))
        val restore = ArrayList<Pair<Grant, Int>>()
        val skipped = ArrayList<Grant>()
        for (grant in data.grants) {
            val pi = if (grant.packageName == context.packageName) null else packageInfo(grant.packageName, grant.userId)
            val uid = pi?.applicationInfo?.uid
            if (pi != null && uid != null && signersMatch(grant.signers, signers(pi))) restore += grant to uid else skipped += grant
        }
        return Plan(data, restore, skipped)
    }

    private fun store(settings: Map<String, Any>) {
        val editor = prefs.edit()
        settings.forEach { (key, value) ->
            when (value) {
                is Boolean -> editor.putBoolean(key, value)
                is Int -> editor.putInt(key, value)
                is String -> editor.putString(key, value)
                is Set<*> -> editor.putStringSet(key, value.map { it as String }.toSet())
            }
        }
        editor.apply()
    }

    /**
     * Applies what the user confirmed in [shown], which comes from the file [name]. The apps are checked again, so one
     * that changed since the dialog opened gets nothing. Returns the grants that were restored.
     */
    @Synchronized
    fun apply(context: Context, shown: Plan, name: String): List<Grant> {
        ShizukuSettings.getLocalPreferences().edit().putString(KEY_RESTORED, name).apply()
        // The interval has the first automatic backup made at once, so it comes last: that one has to hold the grants too.
        val interval = shown.data.settings.filterKeys { it == KEY_INTERVAL || it == KEY_INTERVAL_CUSTOM }
        store(shown.data.settings - interval.keys)
        // A backup from before the templates leaves the ones of this device alone.
        shown.data.templates?.let(ScopeTemplates::save)
        val confirmed = shown.restore.map { it.first }.toSet()
        val restored = plan(context, shown.data).restore.filter { it.first in confirmed }.mapNotNull { (grant, uid) ->
            runCatching {
                // The limits first: the app never has more than the backup gives it.
                if (UsageInsight.scopes(uid) != (grant.scopes to grant.services)) UsageInsight.setScopes(uid, grant.scopes, grant.services)
                AuthorizationManager.grant(grant.packageName, uid)
                grant
            }.getOrNull()
        }
        store(interval)
        return restored
    }
}
