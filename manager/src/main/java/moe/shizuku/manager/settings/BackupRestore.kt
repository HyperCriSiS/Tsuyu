package moe.shizuku.manager.settings

import android.content.ComponentName
import android.net.Uri
import android.os.Build
import android.widget.Toast
import androidx.appcompat.app.AppCompatDelegate
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import moe.shizuku.manager.R
import moe.shizuku.manager.ShizukuSettings
import moe.shizuku.manager.app.AppAlertDialogBuilder
import moe.shizuku.manager.authorization.ScopeTemplates
import moe.shizuku.manager.authorization.confirmWithScreenLock
import moe.shizuku.manager.home.scopesSummary
import moe.shizuku.manager.ktx.setComponentEnabled
import moe.shizuku.manager.receiver.BootReminderReceiver
import moe.shizuku.manager.utils.ActivityLog
import moe.shizuku.manager.utils.Backup
import moe.shizuku.manager.utils.EnvironmentUtils
import moe.shizuku.manager.utils.ShizukuStateMachine
import moe.shizuku.manager.utils.TrustedWifi
import moe.shizuku.manager.utils.UsageInsight
import moe.shizuku.manager.utils.UserHandleCompat
import moe.shizuku.manager.worker.BackupWorker
import moe.shizuku.manager.worker.UpdateCheckWorker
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

// Stands for the saved templates in the list of what a restore changes.
private const val KEY_TEMPLATES = "scope_templates"

private val SECURITY_TITLES = mapOf(
    "confirm_grants" to R.string.settings_confirm_grants,
    "block_requests" to R.string.settings_block_requests,
    "access_log" to R.string.settings_access_log,
    "revoke_unused" to R.string.settings_revoke_unused,
    "trusted_wifi_only" to R.string.settings_keep_wireless_debugging_trusted,
    "trusted_networks" to R.string.settings_trusted_networks,
    "tcp_mode" to R.string.settings_tcp_mode,
    "keep_wireless_debugging" to R.string.settings_keep_wireless_debugging,
    "auto_disable_usb_debugging" to R.string.settings_auto_disable_usb_debugging,
    ScopeTemplates.KEY_NEW_APPS to R.string.settings_new_app_template,
    KEY_TEMPLATES to R.string.scope_template,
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
            fun list(header: Int, part: Map<String, Any>, value: (Any) -> String) {
                if (part.isEmpty()) return
                append("\n\n").append(activity.getString(header))
                part.forEach { (key, new) -> append("\n• ").append(SECURITY_TITLES[key]?.let { activity.getString(it) } ?: key).append(value(new)) }
            }
            list(R.string.backup_restore_turned_on, changes.filterValues { it == true }) { "" }
            list(R.string.backup_restore_turned_off, changes.filterValues { it == false }) { "" }
            // The saved templates are replaced: named, because they decide what apps get later.
            val templates = plan.data.templates.takeIf { Backup.replacesTemplates(it, ScopeTemplates.user()) }
                ?.let { saved -> mapOf(KEY_TEMPLATES to saved.map { it.name }.toSet()) }.orEmpty()
            list(R.string.backup_restore_changed, changes.filterValues { it !is Boolean } + templates) {
                ": " + when (it) {
                    0 -> activity.getString(R.string.off)
                    is Int -> activity.getString(R.string.revoke_unused_after_days, it)
                    is String -> ScopeTemplates.title(activity, it) ?: activity.getString(R.string.off)
                    else -> (it as Set<*>).joinToString()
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
                activity.confirmWithScreenLock(activity.getString(R.string.settings_backup_restore)) {
                    activity.lifecycleScope.launch {
                        val restored = withContext(Dispatchers.IO) { runCatching { Backup.apply(activity, plan) }.getOrDefault(emptyList()) }
                        restored.forEach { ActivityLog.add(ActivityLog.Event.ACCESS_GRANTED, UsageInsight.label(it.packageName)) }
                        applySettings(activity, plan.data.settings.keys)
                    }
                }
            }
            .show()
    }
}

// What the settings screen does when one of the restored settings changes.
private fun applySettings(activity: FragmentActivity, keys: Set<String>) {
    val prefs = ShizukuSettings.getPreferences()
    val canStartOnBoot = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R || EnvironmentUtils.isTelevision() || EnvironmentUtils.isRooted()
    if (ShizukuSettings.Keys.KEY_START_ON_BOOT in keys) {
        ShizukuSettings.setStartOnBoot(activity, canStartOnBoot && prefs.getBoolean(ShizukuSettings.Keys.KEY_START_ON_BOOT, false))
    }
    if (ShizukuSettings.Keys.KEY_WATCHDOG in keys) ShizukuSettings.setWatchdog(activity, ShizukuSettings.getWatchdog())
    activity.packageManager.setComponentEnabled(
        ComponentName(activity, BootReminderReceiver::class.java),
        ShizukuSettings.getRemindAfterBoot() && !ShizukuSettings.getStartOnBoot(activity)
    )
    UpdateCheckWorker.schedule(activity)
    BackupWorker.schedule(activity)
    TrustedWifi.updateWatch(activity)
    UsageInsight.pushOptions()
    ShizukuStateMachine.sendIdleTimeout()
    LocaleDelegate.defaultLocale = ShizukuSettings.getLocale()
    AppCompatDelegate.setDefaultNightMode(ShizukuSettings.getNightMode())
    activity.recreate()
}
