package moe.shizuku.manager.settings

import android.icu.util.MeasureUnit
import android.icu.util.Measure
import android.icu.text.MeasureFormat
import android.app.KeyguardManager
import android.content.ComponentName
import android.net.Uri
import android.os.Build
import android.widget.Toast
import androidx.appcompat.app.AppCompatDelegate
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import moe.shizuku.manager.authorization.sanitizeLabel
import moe.shizuku.manager.R
import moe.shizuku.manager.ShizukuSettings
import moe.shizuku.manager.app.AppAlertDialogBuilder
import moe.shizuku.manager.authorization.ScopeTemplates
import moe.shizuku.manager.authorization.askForScreenLock
import moe.shizuku.manager.authorization.confirmWithScreenLock
import moe.shizuku.manager.home.applyResult
import moe.shizuku.manager.home.scopesSummary
import moe.shizuku.manager.ktx.setComponentEnabled
import moe.shizuku.manager.receiver.BootReminderReceiver
import moe.shizuku.manager.receiver.ShizukuReceiverStarter
import moe.shizuku.manager.utils.ActivityLog
import moe.shizuku.manager.utils.AppLanguage
import moe.shizuku.manager.utils.Backup
import moe.shizuku.manager.utils.EnvironmentUtils
import moe.shizuku.manager.utils.ShizukuStateMachine
import moe.shizuku.manager.utils.StartOnApp
import moe.shizuku.manager.utils.TrustedWifi
import moe.shizuku.manager.utils.UsageInsight
import moe.shizuku.manager.utils.UserHandleCompat
import moe.shizuku.manager.worker.BackupWorker
import moe.shizuku.manager.worker.UpdateCheckWorker
import rikka.html.text.HtmlCompat
import rikka.material.app.LocaleDelegate

/** Lets the user pick a backup from the folder and restore it. Only the running server can check and grant the apps. */
fun showRestore(activity: FragmentActivity) {
    if (!ShizukuStateMachine.isRunning()) {
        Toast.makeText(activity, R.string.backup_needs_service, Toast.LENGTH_LONG).show()
        return
    }
    activity.lifecycleScope.launch {
        val files = withContext(Dispatchers.IO) { runCatching { Backup.files(activity) }.getOrDefault(emptyList()) }
        when (files.size) {
            // The folder may be another one than the backups were saved to, for example after a reinstall.
            0 -> Toast.makeText(activity, activity.getString(R.string.backup_empty_folder, Backup.folder()?.lastPathSegment?.substringAfterLast(':').orEmpty()), Toast.LENGTH_LONG).show()
            1 -> confirmRestore(activity, files[0].first, files[0].second)
            else -> AppAlertDialogBuilder(activity)
                .setTitle(R.string.settings_backup_restore)
                .setItems(files.map { Backup.label(it.first) }.toTypedArray()) { _, which -> confirmRestore(activity, files[which].first, files[which].second) }
                .setNegativeButton(android.R.string.cancel, null)
                .show()
        }
    }
}

// Stand for the saved templates in the list of what a restore changes.
private const val KEY_TEMPLATES = "scope_templates"
private const val KEY_DELETED_TEMPLATES = "deleted_scope_templates"

private val SECURITY_TITLES = mapOf(
    "confirm_grants" to R.string.settings_confirm_grants,
    "app_lock" to R.string.settings_app_lock,
    "block_requests" to R.string.settings_block_requests,
    "access_log" to R.string.settings_access_log,
    "revoke_unused" to R.string.settings_revoke_unused,
    "trusted_wifi_only" to R.string.settings_keep_wireless_debugging_trusted,
    "trusted_networks" to R.string.settings_trusted_networks,
    "tcp_mode" to R.string.settings_tcp_mode,
    "adb_root" to R.string.settings_adb_root,
    "keep_wireless_debugging" to R.string.settings_keep_wireless_debugging,
    "auto_disable_usb_debugging" to R.string.settings_auto_disable_usb_debugging,
    ScopeTemplates.KEY_NEW_APPS to R.string.settings_new_app_template,
    KEY_TEMPLATES to R.string.scope_template,
    KEY_DELETED_TEMPLATES to R.string.scope_template_delete,
    "usage_indicator" to R.string.settings_usage_indicator,
    "activity_log" to R.string.settings_activity_log,
    ShizukuSettings.Keys.KEY_UPDATE_MODE to R.string.check_for_updates,
    "update_auto_install" to R.string.settings_update_auto_install,
    ShizukuSettings.Keys.KEY_IDLE_STOP to R.string.settings_idle_stop,
    "announce_state" to R.string.settings_announce_state,
    "start_on_app" to R.string.settings_start_on_app,
    "start_on_app_packages" to R.string.settings_start_on_app_apps,
)

// Nothing is restored before the user has seen which apps get which access.
private fun confirmRestore(activity: FragmentActivity, name: String, file: Uri) {
    activity.lifecycleScope.launch {
        val plan = withContext(Dispatchers.IO) {
            runCatching { Backup.read(activity, file)?.let { Backup.plan(activity, it) } }.getOrNull()
        }
        if (plan == null) {
            Toast.makeText(activity, R.string.backup_none, Toast.LENGTH_LONG).show()
            return@launch
        }
        fun user(grant: Backup.Grant) = if (grant.userId == UserHandleCompat.myUserId()) "" else " [${grant.userId}]"
        val message = buildString {
            append(Backup.label(name)).append("\n\n").append(activity.getString(R.string.backup_restore_settings))
            // The file may have been changed by another app: what it does to the protection is spelled out.
            val changes = Backup.securityChanges(plan.data.settings, ShizukuSettings.getPreferences().all)
            fun list(header: Int, part: Map<String, Any>, value: (String, Any) -> String) {
                if (part.isEmpty()) return
                append("\n\n").append(activity.getString(header))
                part.forEach { (key, new) -> append("\n• ").append(SECURITY_TITLES[key]?.let { activity.getString(it) } ?: key).append(value(key, new)) }
            }
            list(R.string.backup_restore_turned_on, changes.filterValues { it == true }) { _, _ -> "" }
            list(R.string.backup_restore_turned_off, changes.filterValues { it == false }) { _, _ -> "" }
            // The saved templates are replaced: named, because they decide what apps get later.
            val own = ScopeTemplates.user()
            val templates = mapOf(
                KEY_TEMPLATES to plan.data.templates.takeIf { Backup.replacesTemplates(it, own) }.orEmpty().map { it.name }.toSet(),
                KEY_DELETED_TEMPLATES to Backup.deletedTemplates(plan.data.templates, own),
            ).filterValues { it.isNotEmpty() }
            list(R.string.backup_restore_changed, changes.filterValues { it !is Boolean } + templates) { key, new ->
                ": " + when (new) {
                    0 -> activity.getString(R.string.off)
                    is Int -> if (key == ShizukuSettings.Keys.KEY_IDLE_STOP)
                        MeasureFormat.getInstance(activity.resources.configuration.locales[0], MeasureFormat.FormatWidth.WIDE).format(Measure(new, MeasureUnit.MINUTE))
                        else if (key != ShizukuSettings.Keys.KEY_UPDATE_MODE) activity.getString(R.string.revoke_unused_after_days, new)
                        else activity.getString(if (new == ShizukuSettings.UpdateMode.BETA) R.string.settings_update_beta else R.string.settings_update_stable)
                    is String -> ScopeTemplates.title(activity, new) ?: activity.getString(R.string.scope_template_everything)
                    else -> (new as Set<*>).joinToString { sanitizeLabel(it.toString()) }.ifEmpty { activity.getString(R.string.off) }
                }
            }
            if (plan.restore.isNotEmpty()) {
                append("\n\n").append(activity.getString(R.string.backup_restore_apps))
                plan.restore.forEach { (grant, _) ->
                    append("\n• ").append(UsageInsight.label(grant.packageName)).append(user(grant)).append(": ")
                        .append(scopesSummary(activity, grant.scopes, grant.services))
                }
            }
            if (plan.skipped.isNotEmpty()) {
                append("\n\n").append(activity.getString(R.string.backup_restore_skipped))
                plan.skipped.forEach { append("\n• ").append(it.packageName).append(user(it)) }
            }
        }
        AppAlertDialogBuilder(activity)
            .setTitle(R.string.settings_backup_restore)
            .setMessage(message)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                activity.askBeforeRestore(plan.data.settings) {
                    // Not in the scope of the screen: rebuilt meanwhile, it would leave the settings stored but not applied.
                    CoroutineScope(Dispatchers.Main).launch {
                        val hadTcpMode = ShizukuSettings.getTcpMode()
                        val restored = withContext(Dispatchers.IO) { runCatching { Backup.apply(activity, plan, name) }.getOrDefault(emptyList()) }
                        restored.forEach { ActivityLog.add(ActivityLog.Event.ACCESS_GRANTED, UsageInsight.label(it.packageName)) }
                        // The dialog promised all of them their access.
                        val promised = plan.restore.map { it.first }
                        val (count, failed) = applyResult(promised.map { UsageInsight.label(it.packageName) }, promised.map { it in restored })
                        if (failed.isNotEmpty()) Toast.makeText(activity, activity.getString(R.string.scopes_apply_result, count, failed.joinToString()), Toast.LENGTH_LONG).show()
                        applySettings(activity, plan.data.settings.keys, hadTcpMode && !ShizukuSettings.getTcpMode())
                    }
                }
            }
            .show()
    }
}

// Asks as a grant does. A file that turns the lock of Tsuyu off always asks, as the switch of the lock does.
private fun FragmentActivity.askBeforeRestore(settings: Map<String, Any>, onConfirmed: () -> Unit) {
    val label = getString(R.string.settings_backup_restore)
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && ShizukuSettings.getAppLock() &&
        settings[ShizukuSettings.Keys.KEY_APP_LOCK] == false && getSystemService(KeyguardManager::class.java).isDeviceSecure
    ) askForScreenLock(getString(R.string.settings_app_lock), label, onPassed = onConfirmed)
    else confirmWithScreenLock(label, onConfirmed = onConfirmed)
}

// What the settings screen does when one of the restored settings changes.
private fun applySettings(activity: FragmentActivity, keys: Set<String>, tcpModeTurnedOff: Boolean) {
    val prefs = ShizukuSettings.getPreferences()
    val canStartOnBoot = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R || EnvironmentUtils.isTelevision() || EnvironmentUtils.isRooted()
    if (ShizukuSettings.Keys.KEY_START_ON_BOOT in keys) {
        ShizukuSettings.setStartOnBoot(activity, canStartOnBoot && prefs.getBoolean(ShizukuSettings.Keys.KEY_START_ON_BOOT, false))
    }
    if (ShizukuSettings.Keys.KEY_WATCHDOG in keys) ShizukuSettings.setWatchdog(activity, ShizukuSettings.getWatchdog())
    // A backup does not carry the access that the switch gets.
    if (ShizukuSettings.getStartOnApp()) StartOnApp.allowUsageAccess(activity)
    BootReminderReceiver.sync(activity)
    UpdateCheckWorker.schedule(activity)
    BackupWorker.schedule(activity)
    TrustedWifi.updateWatch(activity)
    UsageInsight.pushOptions()
    ShizukuStateMachine.sendIdleTimeout()
    if (ShizukuSettings.Keys.KEY_LANGUAGE in keys) AppLanguage.set(activity, prefs.getString(ShizukuSettings.Keys.KEY_LANGUAGE, null))
    LocaleDelegate.defaultLocale = ShizukuSettings.getLocale()
    fun redraw() {
        AppCompatDelegate.setDefaultNightMode(ShizukuSettings.getNightMode())
        if (!activity.isDestroyed) activity.recreate()
    }
    if (!tcpModeTurnedOff) return redraw()
    // Also remembers the port that is open now, which the next start closes. The stored setting alone would leave it open.
    ShizukuSettings.setTcpMode(false)
    if (EnvironmentUtils.getAdbTcpPort() <= 0 || activity.isFinishing || activity.isDestroyed) return redraw()
    AppAlertDialogBuilder(activity)
        .setTitle(R.string.settings_restart_dialog_title)
        .setMessage(HtmlCompat.fromHtml(activity.getString(R.string.settings_restart_dialog_message) +
            activity.getString(R.string.settings_restart_dialog_message_wifi_required)))
        .setPositiveButton(android.R.string.ok) { _, _ -> ShizukuReceiverStarter.start(activity, true) }
        .setNegativeButton(android.R.string.cancel, null)
        .setOnDismissListener { redraw() }
        .show()
}
