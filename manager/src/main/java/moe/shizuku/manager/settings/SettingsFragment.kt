package moe.shizuku.manager.settings

import android.Manifest.permission.WRITE_SECURE_SETTINGS
import android.content.pm.PackageManager
import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.graphics.drawable.Drawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import android.text.InputType
import android.text.TextUtils
import android.util.TypedValue
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.result.ActivityResultLauncher
import androidx.appcompat.app.AppCompatDelegate
import androidx.appcompat.app.AlertDialog
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat.Type
import androidx.lifecycle.lifecycleScope
import androidx.preference.*
import androidx.preference.Preference.SummaryProvider
import androidx.recyclerview.widget.RecyclerView
import moe.shizuku.manager.utils.AppLanguage
import moe.shizuku.manager.utils.StartReason
import moe.shizuku.manager.app.AppAlertDialogBuilder
import moe.shizuku.manager.app.AppBarActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlin.coroutines.resume
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.CancellableContinuation
import moe.shizuku.manager.R
import moe.shizuku.manager.management.AppsCache
import moe.shizuku.manager.home.HomeActivity
import moe.shizuku.manager.ShizukuSettings
import moe.shizuku.manager.ShizukuSettings.Keys.*
import moe.shizuku.manager.adb.AdbStarter
import moe.shizuku.manager.authorization.AuthorizationManager
import moe.shizuku.manager.authorization.AppLock
import moe.shizuku.manager.authorization.askForScreenLock
import moe.shizuku.manager.authorization.confirmWithScreenLock
import moe.shizuku.manager.authorization.isDeviceSecure
import moe.shizuku.manager.authorization.SCREEN_LOCK
import moe.shizuku.manager.service.WatchdogService
import moe.shizuku.manager.app.SnackbarHelper
import moe.shizuku.manager.app.ThemeHelper
import moe.shizuku.manager.ktx.isComponentEnabled
import moe.shizuku.manager.ktx.setComponentEnabled
import moe.shizuku.manager.ktx.toHtml
import moe.shizuku.manager.receiver.BootCompleteReceiver
import moe.shizuku.manager.receiver.BootReminderReceiver
import moe.shizuku.manager.receiver.ShizukuReceiverStarter
import moe.shizuku.manager.utils.CustomTabsHelper
import moe.shizuku.manager.worker.BackupWorker
import moe.shizuku.manager.worker.UpdateCheckWorker
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import moe.shizuku.manager.utils.Backup
import android.widget.EditText
import moe.shizuku.manager.utils.AdbEnvironment
import moe.shizuku.manager.utils.EnvironmentUtils
import moe.shizuku.manager.utils.SettingsHelper
import moe.shizuku.manager.utils.ShizukuStateMachine
import moe.shizuku.manager.utils.StartOnApp
import moe.shizuku.manager.utils.TrustedWifi
import moe.shizuku.manager.utils.UsageInsight
import moe.shizuku.manager.utils.UserHandleCompat
import moe.shizuku.manager.utils.tryToOpen
import rikka.core.util.ResourceUtils
import rikka.html.text.HtmlCompat
import rikka.material.app.LocaleDelegate
import rikka.recyclerview.addEdgeSpacing
import rikka.recyclerview.addItemSpacing
import rikka.recyclerview.fixEdgeEffect
import rikka.shizuku.manager.ShizukuLocales
import android.widget.TextView
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import java.util.*

private const val KEY_BACKUP_NOW = "backup_now"
private const val STATE_AFTER_BATTERY = "after_battery"
private const val STATE_AFTER_FOLDER = "after_backup_folder"
private const val SERVER_WAIT_MS = 3_000L

class SettingsFragment : PreferenceFragmentCompat(), SharedPreferences.OnSharedPreferenceChangeListener {

    private lateinit var startOnBootPreference: TwoStatePreference
    private lateinit var watchdogPreference: TwoStatePreference
    private lateinit var tcpModePreference: TwoStatePreference
    private lateinit var tcpPortPreference: EditTextPreference
    private lateinit var bootModePreference: Preference
    private lateinit var languagePreference: ListPreference
    private lateinit var translationContributorsPreference: Preference
    private lateinit var nightModePreference: IntegerSimpleMenuPreference
    private lateinit var blackNightThemePreference: TwoStatePreference
    private lateinit var useSystemColorPreference: TwoStatePreference
    private lateinit var updateModePreference: IntegerSimpleMenuPreference
    private lateinit var helpPreference: Preference
    private lateinit var reportBugPreference: Preference
    private lateinit var legacyPairingPreference: TwoStatePreference

    private lateinit var batteryOptimizationListener: ActivityResultLauncher<Intent>
    private val notificationPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) {}
    private var batteryOptimizationContinuation: CancellableContinuation<Boolean>? = null

    // The settings that wait for an answer of Android. By key, because the screen may be built anew until then.
    private var afterBattery: String? = null
    private var afterBackupFolder: String? = null
    private val backupFolder = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        val key = afterBackupFolder
        afterBackupFolder = null
        if (uri != null) {
            Backup.setFolder(requireContext(), uri)
            updateBackup()
        }
        if (key != null) lifecycleScope.launch {
            // A process that has just started gets the server a moment later.
            if (uri != null) withTimeoutOrNull(SERVER_WAIT_MS) { while (!ShizukuStateMachine.isRunning()) delay(100) }
            onBackupFolder(key, uri != null)
        }
    }

    /** Goes on with what the row [key] is for. [chosen] is false if the user canceled. */
    private fun onBackupFolder(key: String, chosen: Boolean) {
        if (key == Backup.KEY_INTERVAL) {
            // Without a folder they stay off.
            if (!chosen) findPreference<IntegerSimpleMenuPreference>(key)!!.run {
                value = 0
                showBackupInterval(value)
                BackupWorker.schedule(requireContext())
            }
        } else if (chosen) {
            if (key == KEY_BACKUP_NOW) backupNow() else showRestore(requireActivity())
        }
    }

    private fun showBackupInterval(value: Int) {
        findPreference<Preference>(Backup.KEY_INTERVAL)!!.summary = if (value == Backup.CUSTOM)
            getString(R.string.backup_interval_custom_title) + ": " + Backup.customDays() else "%s"
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(STATE_AFTER_BATTERY, afterBattery)
        outState.putString(STATE_AFTER_FOLDER, afterBackupFolder)
    }

    private fun withBackupFolder(key: String) {
        if (Backup.hasAccess(requireContext())) return onBackupFolder(key, true)
        afterBackupFolder = key
        if (requireContext().tryToOpen { backupFolder.launch(Backup.folderDocument()) }) return
        afterBackupFolder = null
        // Not at once: the setting that asked is still about to store its new value.
        requireView().post { if (isAdded) onBackupFolder(key, false) }
    }

    private fun updateBackup() {
        findPreference<Preference>("backup_folder")!!.summary =
            Backup.folder()?.takeIf { Backup.hasAccess(requireContext()) }?.lastPathSegment?.substringAfterLast(':')
        findPreference<Preference>(KEY_BACKUP_NOW)!!.summary = Backup.lastFile()?.let { getString(R.string.backup_last, Backup.label(it)) }
    }

    private fun backupNow() {
        val context = requireContext()
        if (!ShizukuStateMachine.isRunning()) {
            SnackbarHelper.show(context, requireView(), getString(R.string.backup_needs_service))
            return
        }
        lifecycleScope.launch {
            val name = withContext(Dispatchers.IO) { runCatching { Backup.write(context.applicationContext) }.getOrNull() }
            val message = if (name != null) getString(R.string.backup_saved, name) else getString(R.string.backup_failed)
            Toast.makeText(context, message, Toast.LENGTH_LONG).show()
            if (isAdded) updateBackup()
        }
    }

    // The state changes on the thread of whoever changes it, as a start in the background that fails.
    private val stateListener: (ShizukuStateMachine.State) -> Unit = {
        activity?.runOnUiThread {
            if (isAdded && ShizukuStateMachine.isRunning()) {
                tcpModePreference.icon = maybeGetRestartIcon(KEY_TCP_MODE)
                tcpPortPreference.icon = maybeGetRestartIcon(KEY_TCP_PORT)
            }
        }
    }

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        val context = requireContext()
        afterBattery = savedInstanceState?.getString(STATE_AFTER_BATTERY)
        afterBackupFolder = savedInstanceState?.getString(STATE_AFTER_FOLDER)

        preferenceManager.setStorageDeviceProtected()
        preferenceManager.sharedPreferencesName = ShizukuSettings.NAME
        preferenceManager.sharedPreferencesMode = Context.MODE_PRIVATE
        setPreferencesFromResource(R.xml.settings, null)
        // Rows without a switch open something, except the note and the backup, which is made right away.
        for (category in preferenceScreen.children.filterIsInstance<PreferenceCategory>()) {
            category.children.filter { it !is TwoStatePreference && it.isSelectable && it.key != KEY_BACKUP_NOW }
                .forEach { it.widgetLayoutResource = R.layout.preference_chevron }
        }

        startOnBootPreference = findPreference(KEY_START_ON_BOOT)!!
        watchdogPreference = findPreference(KEY_WATCHDOG)!!
        tcpModePreference = findPreference(KEY_TCP_MODE)!!
        tcpPortPreference = findPreference(KEY_TCP_PORT)!!
        languagePreference = findPreference(KEY_LANGUAGE)!!
        translationContributorsPreference = findPreference(KEY_TRANSLATION_CONTRIBUTORS)!!
        nightModePreference = findPreference(KEY_NIGHT_MODE)!!
        blackNightThemePreference = findPreference(KEY_BLACK_NIGHT_THEME)!!
        useSystemColorPreference = findPreference(KEY_USE_SYSTEM_COLOR)!!
        updateModePreference = findPreference(KEY_UPDATE_MODE)!!
        helpPreference = findPreference(KEY_HELP)!!
        reportBugPreference = findPreference(KEY_REPORT_BUG)!!
        legacyPairingPreference = findPreference(KEY_LEGACY_PAIRING)!!

        batteryOptimizationListener = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
            val accepted = SettingsHelper.isIgnoringBatteryOptimizations(requireContext())
            // The wait may have ended already: a second answer crashed the app after "Allow".
            val waiting = batteryOptimizationContinuation
            val key = afterBattery
            batteryOptimizationContinuation = null
            afterBattery = null
            if (waiting?.isActive == true) waiting.resume(accepted)
            // The screen was built anew meanwhile, and nobody waits any more.
            else if (waiting == null && accepted) when (key) {
                KEY_START_ON_BOOT -> setStartOnBoot(true)
                KEY_WATCHDOG -> setWatchdog(true)
            }
        }

        startOnBootPreference.apply {
            if (
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.R ||
                EnvironmentUtils.isTelevision() ||
                EnvironmentUtils.isRooted()
            ) {
                isChecked = ShizukuSettings.getStartOnBoot(context)

                setOnPreferenceChangeListener { _, newValue ->
                    if (newValue is Boolean) {
                        val doToggle = {
                            maybeToggleBatterySensitiveSetting(KEY_START_ON_BOOT, newValue) { result ->
                                if (result) setStartOnBoot(newValue)
                            }
                        }

                        // https://r.android.com/2128832
                        if (
                            newValue &&
                            !EnvironmentUtils.isTelevision() &&
                            Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU
                        ) {
                            AppAlertDialogBuilder(context)
                                .setTitle(android.R.string.dialog_alert_title)
                                .setMessage(R.string.settings_start_on_boot_bug)
                                .setPositiveButton(android.R.string.ok) { _, _ -> doToggle() }
                                .setNegativeButton(android.R.string.cancel) { _, _ -> isChecked = !newValue }
                                .show()
                        } else { doToggle() }
                    }
                    false
                }
            } else {
                isEnabled = false
                isChecked = false
                summary = context.getString(R.string.settings_start_on_boot_summary)
            }
        }

        syncBootReminder()
        findPreference<Preference>(KEY_REMIND_AFTER_BOOT)!!.setOnPreferenceChangeListener { _, newValue ->
            val enable = newValue as Boolean
            BootReminderReceiver.sync(context, enable)
            if (enable) {
                ShizukuSettings.setBootHandled()
                askForNotifications()
            }
            true
        }

        watchdogPreference.apply {
            // The setting and not the service, which may only be on its way: the switch stores what it shows.
            isChecked = ShizukuSettings.getWatchdog()

            setOnPreferenceChangeListener { _, newValue ->
                if (newValue is Boolean) {
                    maybeToggleBatterySensitiveSetting(KEY_WATCHDOG, newValue) { result ->
                        if (result) setWatchdog(newValue)
                    }
                }
                false
            }
        }

        tcpModePreference.apply {
            if (EnvironmentUtils.isTlsSupported()) {
                summary = context.getString(R.string.settings_tcp_mode_summary)
                icon = maybeGetRestartIcon(KEY_TCP_MODE)
                setOnPreferenceChangeListener { _, newValue ->
                    if (newValue is Boolean) {
                        val applyChange: () -> Unit = {
                            ShizukuSettings.setTcpMode(newValue)
                            isChecked = newValue
                            isEnabled = true
                            summary = context.getString(R.string.settings_tcp_mode_summary)
                            icon = maybeGetRestartIcon(KEY_TCP_MODE)
                            tcpPortPreference.isVisible = newValue
                        }
                        
                        if (!newValue && !ShizukuStateMachine.isRunning() && needsRestart(KEY_TCP_MODE, newValue)) {
                            promptStopTcp { applyChange() }
                        } else maybePromptRestart (KEY_TCP_MODE, newValue) { applyChange() }
                    }
                    false
                }
            } else if (EnvironmentUtils.isTelevision()) {
                isEnabled = false
                isChecked = true
            } else {
                isVisible = false
            }
        }

        // With su the service has root rights anyway, and does not start over adb.
        findPreference<TwoStatePreference>(KEY_ADB_ROOT)!!.apply {
            isVisible = EnvironmentUtils.isAdbRootSupported() && !EnvironmentUtils.isRooted()
            setOnPreferenceChangeListener { _, newValue ->
                val change = { maybePromptRestart(KEY_ADB_ROOT, newValue) { isChecked = newValue as Boolean } }
                // Every app with access gets more rights, so it asks as a grant does.
                if (newValue == true) requireActivity().confirmWithScreenLock(title.toString()) { change() } else change()
                false
            }
        }

        // Wireless debugging only exists where Shizuku can start over TLS.
        findPreference<IntegerSimpleMenuPreference>(KEY_WIRELESS_MODE)!!.apply {
            isVisible = EnvironmentUtils.isTlsSupported()
            setOnPreferenceChangeListener { _, newValue ->
                val mode = TrustedWifi.Mode.entries[newValue as Int]
                // Without a network it would go off at once, so the choice counts only together with one.
                if (mode == TrustedWifi.Mode.TRUSTED) chooseTrustedNetworks() else {
                    TrustedWifi.setMode(mode)
                    warnStartOnBoot()
                }
                mode != TrustedWifi.Mode.TRUSTED
            }
        }

        // Without usage access it would never see an app open, so it stays off until access is given.
        findPreference<TwoStatePreference>(KEY_START_ON_APP)!!.apply {
            setOnPreferenceChangeListener { _, newValue ->
                if (newValue != true || StartOnApp.hasUsageAccess(context)) return@setOnPreferenceChangeListener true
                lifecycleScope.launch {
                    // Off the main thread, so a hanging server can't freeze the app.
                    val allowed = withContext(Dispatchers.IO) { StartOnApp.allowUsageAccess(context) }
                    if (!isAdded) return@launch
                    if (allowed) isChecked = true
                    else AppAlertDialogBuilder(context)
                        .setMessage(R.string.settings_start_on_app_usage_access)
                        .setPositiveButton(android.R.string.ok) { _, _ ->
                            runCatching { startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS)) }
                        }
                        .setNegativeButton(android.R.string.cancel, null)
                        .show()
                }
                false
            }
        }
        updateStartOnAppSummary()
        findPreference<Preference>(KEY_START_ON_APP_PACKAGES)!!.setOnPreferenceClickListener {
            showStartOnAppPicker()
            true
        }

        findPreference<Preference>(KEY_TRUSTED_NETWORKS)!!.apply {
            setOnPreferenceClickListener {
                chooseTrustedNetworks()
                true
            }
        }

        // Shows and changes the setting of Android itself, so nothing is stored here.
        findPreference<TwoStatePreference>("keep_adb_authorization")!!.apply {
            isEnabled = context.checkSelfPermission(WRITE_SECURE_SETTINGS) == PackageManager.PERMISSION_GRANTED
            isChecked = SettingsHelper.isAdbKeyKept(context)
            setOnPreferenceChangeListener { _, newValue -> SettingsHelper.setAdbKeyKept(context, newValue as Boolean) }
        }

        // The prompt needs the device credential option of Android 11.
        findPreference<Preference>(KEY_CONFIRM_GRANTS)!!.isVisible = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R
        findPreference<TwoStatePreference>(KEY_APP_LOCK)!!.apply {
            isVisible = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R
            // Asks both ways: turning it on shows that the user can get back in.
            setOnPreferenceChangeListener { _, newValue ->
                if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return@setOnPreferenceChangeListener false
                if (!context.isDeviceSecure()) {
                    if (newValue == false) return@setOnPreferenceChangeListener true
                    // Android offers to set one up. Not every device has that page, then the question below says what is missing.
                    val setup = Intent(Settings.ACTION_BIOMETRIC_ENROLL).putExtra(Settings.EXTRA_BIOMETRIC_AUTHENTICATORS_ALLOWED, SCREEN_LOCK)
                    if (runCatching { startActivity(setup) }.isSuccess) return@setOnPreferenceChangeListener false
                }
                requireActivity().askForScreenLock(title.toString()) {
                    AppLock.pass(SystemClock.elapsedRealtime())
                    isChecked = newValue as Boolean
                    (activity as? AppBarActivity)?.updatePreview()
                }
                false
            }
        }
        // Turning a protection off asks as a grant does. Otherwise whoever wants past it turns it off first.
        for (key in listOf(KEY_CONFIRM_GRANTS, KEY_BLOCK_REQUESTS)) {
            findPreference<TwoStatePreference>(key)!!.setOnPreferenceChangeListener { preference, newValue ->
                if (newValue != false) return@setOnPreferenceChangeListener true
                requireActivity().confirmWithScreenLock("${preference.title}: ${getString(R.string.off)}") {
                    (preference as TwoStatePreference).isChecked = false
                }
                false
            }
        }

        findPreference<Preference>(KEY_ANNOUNCE_STATE)!!.summary =
            context.getString(R.string.settings_announce_state_summary, ShizukuStateMachine.ACTION_STATE_CHANGED)

        // Without USB debugging adbd stops, and the TCP port with it: say so where TCP mode is on.
        findPreference<TwoStatePreference>(KEY_AUTO_DISABLE_USB_DEBUGGING)!!.apply {
            setOnPreferenceChangeListener { _, newValue ->
                if (newValue != true || !tcpModePreference.isVisible || !tcpModePreference.isChecked) return@setOnPreferenceChangeListener true
                AppAlertDialogBuilder(context)
                    .setMessage(R.string.settings_auto_disable_usb_debugging_tcp)
                    .setPositiveButton(android.R.string.ok) { _, _ -> isChecked = true }
                    .setNegativeButton(android.R.string.cancel, null)
                    .show()
                false
            }
        }

        findPreference<IntegerSimpleMenuPreference>(KEY_LIVENESS_INTERVAL)!!.apply {
            entries = (intArrayOf(15, 30, 60, 120).map { context.getString(R.string.liveness_interval_minutes, it) } +
                context.getString(R.string.update_interval_custom)).toTypedArray()
            fun showSummary(minutes: Int) {
                summary = context.getString(R.string.liveness_interval_minutes, minutes)
            }
            showSummary(ShizukuSettings.getLivenessIntervalMinutes())
            setOnPreferenceChangeListener { _, newValue ->
                if (newValue != ShizukuSettings.LIVENESS_CUSTOM) {
                    showSummary(newValue as Int)
                    return@setOnPreferenceChangeListener true
                }
                askNumber(R.string.liveness_interval_custom_title, ShizukuSettings.getLivenessIntervalMinutes(), 15..24 * 60) {
                    ShizukuSettings.getPreferences().edit().putInt(KEY_LIVENESS_INTERVAL_CUSTOM, it).apply()
                    value = ShizukuSettings.LIVENESS_CUSTOM
                    showSummary(it)
                }
                false
            }
        }

        bootModePreference = findPreference(KEY_BOOT_MODE)!!
        findPreference<IntegerSimpleMenuPreference>(UsageInsight.KEY_REVOKE_UNUSED)!!.apply {
            entries = arrayOf<CharSequence>(
                context.getString(R.string.off),
                context.getString(R.string.revoke_unused_after_days, 30),
                context.getString(R.string.revoke_unused_after_days, 90),
            )
            summary = "%s\n" + context.getString(R.string.settings_revoke_unused_summary)
        }

        tcpPortPreference.apply {
            isVisible = tcpModePreference.isVisible && tcpModePreference.isChecked
            icon = maybeGetRestartIcon(KEY_TCP_PORT)

            setOnBindEditTextListener { editText ->
                editText.hint = context.getString(R.string.settings_tcp_port_hint)
                editText.inputType = InputType.TYPE_CLASS_NUMBER
                editText.setSelection(editText.text.length)
            }

            summaryProvider = SummaryProvider<EditTextPreference> { pref ->
                val text = pref.text
                if (text.isNullOrEmpty()) context.getString(R.string.settings_tcp_port_default) else text
            }

            setOnPreferenceChangeListener { _, newValue ->
                val port = (newValue as? String)?.toIntOrNull()
                // An empty field stands for the default, a number that is too large does not.
                if (if (port == null) (newValue as? String).isNullOrEmpty() else port in 1..65535) {
                    val applyChange: () -> Unit = {
                        ShizukuSettings.setTcpPort(port)
                        text = port?.toString()
                        icon = maybeGetRestartIcon(KEY_TCP_PORT)
                    }
                    maybePromptRestart (KEY_TCP_PORT, port ?: 5555) { applyChange() }
                } else {
                    SnackbarHelper.show(context, requireView(), context.getString(R.string.snackbar_invalid_port))
                }
                false
            }
        }

        languagePreference.setOnPreferenceChangeListener { _, newValue ->
            if (newValue is String) AppLanguage.set(context, newValue)
            // From Android 13 on Android draws the screens anew.
            if (newValue is String && Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
                val locale: Locale = if ("SYSTEM" == newValue) {
                    LocaleDelegate.systemLocale
                } else {
                    Locale.forLanguageTag(newValue)
                }
                LocaleDelegate.defaultLocale = locale
                // Shows its notification anew.
                if (ShizukuSettings.getWatchdog()) WatchdogService.start(context)
                activity?.recreate()
            }
            true
        }

        setupLocalePreference(languagePreference)

        nightModePreference.apply {
            value = ShizukuSettings.getNightMode()
            setOnPreferenceChangeListener { _, value ->
                if (value is Int) {
                    if (ShizukuSettings.getNightMode() != value) {
                        AppCompatDelegate.setDefaultNightMode(value)
                        activity?.recreate()
                    }
                }
                true
            }
        }

        blackNightThemePreference.apply {
            if (ShizukuSettings.getNightMode() != AppCompatDelegate.MODE_NIGHT_NO) {
                isChecked = ThemeHelper.isBlackNightTheme(context)
                setOnPreferenceChangeListener { _, _ ->
                    if (ResourceUtils.isNightMode(context.resources.configuration))
                        activity?.recreate()
                    true
                }
            } else isVisible = false
        }

        // System colors replace the gold, so the gold style has nothing to change then.
        findPreference<Preference>(KEY_GOLD_STYLE)!!.apply {
            isEnabled = !ThemeHelper.isUsingSystemColor()
            setOnPreferenceChangeListener { _, value ->
                if (value != ThemeHelper.getGoldStyle()) activity?.recreate()
                true
            }
        }

        useSystemColorPreference.apply {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                isChecked = ThemeHelper.isUsingSystemColor()
                setOnPreferenceChangeListener { _, value ->
                    if (value is Boolean) {
                        if (ThemeHelper.isUsingSystemColor() != value)
                            activity?.recreate()
                    }
                    true
                }
            } else isVisible = false
        }

        translationContributorsPreference.apply {
            val contributors = context.getString(R.string.translation_contributors).toHtml().toString()
            if (contributors.isNotBlank()) {
                summary = contributors
            } else isVisible = false
        }

        updateModePreference.value = ShizukuSettings.getUpdateMode()
        updateBackgroundState()

        findPreference<IntegerSimpleMenuPreference>(UpdateCheckWorker.KEY_INTERVAL)!!.apply {
            fun showSummary(value: Int) {
                val hours = UpdateCheckWorker.intervalHours()
                summary = if (value == UpdateCheckWorker.CUSTOM)
                    resources.getQuantityString(R.plurals.update_interval_hours, hours, hours) else "%s"
            }
            showSummary(value)
            setOnPreferenceChangeListener { _, newValue ->
                if (newValue != UpdateCheckWorker.CUSTOM) {
                    showSummary(newValue as Int)
                    return@setOnPreferenceChangeListener true
                }
                askNumber(R.string.update_interval_custom_title, UpdateCheckWorker.intervalHours(), 1..24 * 30) { hours ->
                    ShizukuSettings.getPreferences().edit()
                        .putInt(UpdateCheckWorker.KEY_INTERVAL_CUSTOM, hours).apply()
                    value = UpdateCheckWorker.CUSTOM
                    showSummary(value)
                }
                false
            }
        }

        updateBackup()
        findPreference<Preference>("backup_folder")!!.setOnPreferenceClickListener {
            context.tryToOpen { backupFolder.launch(Backup.folderDocument()) }
            true
        }
        findPreference<Preference>(KEY_BACKUP_NOW)!!.setOnPreferenceClickListener {
            withBackupFolder(KEY_BACKUP_NOW)
            true
        }
        findPreference<Preference>("backup_restore")!!.setOnPreferenceClickListener {
            withBackupFolder(it.key)
            true
        }
        findPreference<IntegerSimpleMenuPreference>(Backup.KEY_KEEP)!!.entries = arrayOf<CharSequence>("1", "3", "5", "10", "30")
        findPreference<IntegerSimpleMenuPreference>(Backup.KEY_INTERVAL)!!.apply {
            showBackupInterval(value)
            setOnPreferenceChangeListener { _, newValue ->
                if (newValue != Backup.CUSTOM) {
                    showBackupInterval(newValue as Int)
                    // Automatic backups need a folder: ask for one right away.
                    if (newValue != 0) withBackupFolder(Backup.KEY_INTERVAL)
                    return@setOnPreferenceChangeListener true
                }
                askNumber(R.string.backup_interval_custom_title, Backup.customDays(), 1..Backup.MAX_DAYS) { days ->
                    ShizukuSettings.getPreferences().edit().putInt(Backup.KEY_INTERVAL_CUSTOM, days).apply()
                    value = Backup.CUSTOM
                    showBackupInterval(value)
                    withBackupFolder(Backup.KEY_INTERVAL)
                }
                false
            }
        }

        helpPreference.setOnPreferenceClickListener {
            CustomTabsHelper.launchUrlOrCopy(context, context.getString(R.string.help_url))
            true
        }

        findPreference<Preference>("diagnostics")!!.setOnPreferenceClickListener {
            startActivity(Intent(context, DiagnosticsActivity::class.java))
            true
        }

        reportBugPreference.setOnPreferenceClickListener {
            BugReportDialog().show(parentFragmentManager, "BugReportDialog")
            true
        }

        legacyPairingPreference.apply {
            isVisible = !EnvironmentUtils.isTelevision()
        }

        // In a work profile and for other users nothing starts by itself: Tsuyu there uses the service of the main user.
        if (UserHandleCompat.myUserId() > 0) {
            for (key in listOf(
                KEY_START_ON_BOOT, KEY_REMIND_AFTER_BOOT, "category_reliability", "category_on_demand",
                // These count for the whole device, or the server takes them only from the main user.
                "category_connection", UsageInsight.KEY_REVOKE_UNUSED, UsageInsight.KEY_INDICATOR, UsageInsight.KEY_ACCESS_LOG,
                KEY_RESTART_AFTER_UPDATE, KEY_BLOCK_REQUESTS,
            )) {
                findPreference<Preference>(key)!!.isVisible = false
            }
        }

        updateDependents()
    }

    // Background search needs "Check for updates" to be on.
    // The reminder is for devices without start on boot. The stored value stays, the receiver follows both.
    /** The same as turning on the switch, with the battery prompt and the local network request. */
    fun turnOnStartOnBoot() {
        if (startOnBootPreference.isEnabled) startOnBootPreference.callChangeListener(true)
    }

    /** For settings that report back through a notification. */
    private fun askForNotifications() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            notificationPermission.launch(android.Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    private fun syncBootReminder() {
        val context = requireContext()
        val startOnBoot = ShizukuSettings.getStartOnBoot(context)
        findPreference<Preference>(KEY_REMIND_AFTER_BOOT)!!.apply {
            isEnabled = !startOnBoot
            summary = if (startOnBoot) context.getString(R.string.settings_remind_after_boot_summary_boot) else null
        }
        BootReminderReceiver.sync(context)
    }

    private fun updateBackgroundState() {
        val online = ShizukuSettings.getUpdateMode() != ShizukuSettings.UpdateMode.OFF
        findPreference<Preference>(UpdateCheckWorker.KEY_ENABLED)!!.isEnabled = online
        // The notes come from GitHub, like the update check.
        findPreference<Preference>(ShizukuSettings.Keys.KEY_WHATS_NEW)!!.isEnabled = online
    }

    override fun onResume() {
        super.onResume()
        preferenceScreen.sharedPreferences?.registerOnSharedPreferenceChangeListener(this)
        ShizukuStateMachine.addListener(stateListener)
        // It is not stored under its own key, so the state a recreated screen brings back may be an old one.
        findPreference<IntegerSimpleMenuPreference>(KEY_WIRELESS_MODE)!!.value = TrustedWifi.mode().ordinal
    }

    override fun onPause() {
        ShizukuStateMachine.removeListener(stateListener)
        preferenceScreen.sharedPreferences?.unregisterOnSharedPreferenceChangeListener(this)
        super.onPause()
    }

    override fun onSharedPreferenceChanged(sharedPreferences: SharedPreferences, key: String?) {
        if (key == KEY_START_ON_APP || key == ShizukuSettings.Keys.KEY_WATCHDOG) BootReminderReceiver.sync(requireContext())
        when (key) {
            AppsCache.KEY_ENABLED -> if (!sharedPreferences.getBoolean(key, true)) AppsCache.clear()
            KEY_WATCHDOG -> watchdogPreference.isChecked = ShizukuSettings.isWatchdogRunning()
            // The running watchdog picks the change up when it is started again.
            KEY_START_ON_APP, KEY_LIVENESS_PROBE, KEY_LIVENESS_SCREEN_OFF, KEY_LIVENESS_INTERVAL, KEY_LIVENESS_INTERVAL_CUSTOM ->
                if (ShizukuSettings.isWatchdogRunning()) WatchdogService.start(requireContext())
            KEY_START_ON_APP_PACKAGES -> updateStartOnAppSummary()
            KEY_TRUSTED_WIFI_ONLY, KEY_KEEP_WIRELESS_DEBUGGING, KEY_TRUSTED_NETWORKS -> TrustedWifi.updateWatch(requireContext())
            UsageInsight.KEY_ACCESS_LOG, UsageInsight.KEY_REVOKE_UNUSED, ShizukuSettings.Keys.KEY_BLOCK_REQUESTS, KEY_APP_LOCK -> UsageInsight.pushOptions()
            ShizukuSettings.Keys.KEY_IDLE_STOP -> ShizukuStateMachine.sendIdleTimeout()
            UsageInsight.KEY_INDICATOR -> {
                UsageInsight.pushOptions()
                if (sharedPreferences.getBoolean(key, false)) askForNotifications()
                else UsageInsight.showIndicator(emptyList())
            }
            Backup.KEY_INTERVAL, Backup.KEY_INTERVAL_CUSTOM -> BackupWorker.schedule(requireContext())
            KEY_UPDATE_MODE, UpdateCheckWorker.KEY_ENABLED, UpdateCheckWorker.KEY_INTERVAL,
            UpdateCheckWorker.KEY_INTERVAL_CUSTOM -> {
                updateBackgroundState()
                UpdateCheckWorker.schedule(requireContext())
                if (key == UpdateCheckWorker.KEY_ENABLED && sharedPreferences.getBoolean(key, false)) askForNotifications()
            }
        }
        updateDependents()
    }

    /** Options that only matter while another one is on are hidden while it is off. */
    private fun updateDependents() {
        val context = requireContext()
        fun show(key: String, visible: Boolean) {
            findPreference<Preference>(key)!!.isVisible = visible
        }
        // Opening only the TCP port at boot needs TCP mode, a start over adb, and USB debugging left on.
        bootModePreference.isVisible = startOnBootPreference.isEnabled && ShizukuSettings.getStartOnBoot(context) &&
            EnvironmentUtils.isTlsSupported() && ShizukuSettings.getTcpMode() && !ShizukuSettings.getAutoDisableUsbDebugging() &&
            ShizukuSettings.getLastLaunchMode() != ShizukuSettings.LaunchMethod.ROOT
        val watchdog = ShizukuSettings.getWatchdog()
        show(KEY_LIVENESS_PROBE, watchdog)
        show(KEY_LIVENESS_SCREEN_OFF, watchdog && ShizukuSettings.getLivenessProbe())
        show(KEY_LIVENESS_INTERVAL, watchdog && ShizukuSettings.getLivenessScreenOff())
        show(KEY_START_ON_APP_PACKAGES, watchdog && ShizukuSettings.getStartOnApp())
        show(KEY_TRUSTED_NETWORKS, EnvironmentUtils.isTlsSupported() && TrustedWifi.mode() == TrustedWifi.Mode.TRUSTED)
        findPreference<Preference>(KEY_TRUSTED_NETWORKS)!!.summary = ShizukuSettings.getTrustedNetworks().sorted().joinToString()
        // Escaped, because the preference formats its summary with the chosen entry.
        findPreference<Preference>(KEY_WIRELESS_MODE)!!.summary = "%s. " + context.getString(
            if (TrustedWifi.breaksStartOnBoot(context)) R.string.settings_keep_wireless_debugging_boot
            else R.string.settings_keep_wireless_debugging_summary
        ).replace("%", "%%")
        val updates = findPreference<TwoStatePreference>(UpdateCheckWorker.KEY_ENABLED)!!.let { it.isEnabled && it.isChecked }
        show(UpdateCheckWorker.KEY_INTERVAL, updates)
        show("update_auto_install", updates)
    }

    private fun updateStartOnAppSummary() {
        findPreference<Preference>(KEY_START_ON_APP_PACKAGES)!!.summary =
            getString(R.string.settings_start_on_app_apps_count, ShizukuSettings.getStartOnAppPackages().size)
    }

    private fun askNumber(title: Int, current: Int, range: IntRange, then: (Int) -> Unit) {
        val context = requireContext()
        val pad = (24 * resources.displayMetrics.density).toInt()
        val input = EditText(context).apply {
            inputType = InputType.TYPE_CLASS_NUMBER
            setText(current.toString())
        }
        AppAlertDialogBuilder(context)
            .setTitle(title)
            .setView(FrameLayout(context).apply { setPadding(pad, pad / 2, pad, 0); addView(input) })
            .setPositiveButton(android.R.string.ok) { _, _ -> input.text.toString().toIntOrNull()?.coerceIn(range)?.let(then) }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    override fun onCreateRecyclerView(
        inflater: LayoutInflater,
        parent: ViewGroup,
        savedInstanceState: Bundle?
    ): RecyclerView {
        val recyclerView = super.onCreateRecyclerView(inflater, parent, savedInstanceState)
        recyclerView.applySettingsInsets()
        return recyclerView
    }

    // Only apps that asked for access are offered. The running server knows them, otherwise the list of its last run is used.
    private fun showStartOnAppPicker() {
        val context = requireContext()
        lifecycleScope.launch {
            // Off the main thread, so a hanging server can't freeze the app.
            val apps = withContext(Dispatchers.IO) {
                (runCatching { AuthorizationManager.getPackages() }.getOrNull()
                    ?.map { it.packageName to (it.applicationInfo?.loadLabel(context.packageManager)?.toString() ?: it.packageName) }
                    ?: AppsCache.load().map { it.packageName to it.label }.takeIf { it.isNotEmpty() })
                    ?.distinctBy { it.first }
            }
            if (!isAdded) return@launch
            if (apps == null) {
                val message = context.getString(R.string.home_status_service_not_running, context.getString(R.string.service_name))
                SnackbarHelper.show(context, requireView(), message)
                return@launch
            }
            val names = apps.map { it.first }
            val labels = apps.map { it.second }
            val chosen = ShizukuSettings.getStartOnAppPackages().toMutableSet()
            AppAlertDialogBuilder(context)
                .setTitle(R.string.settings_start_on_app_apps)
                .setMultiChoiceItems(labels.toTypedArray(), BooleanArray(names.size) { names[it] in chosen }) { _, which, checked ->
                    if (checked) chosen += names[which] else chosen -= names[which]
                }
                .setPositiveButton(android.R.string.ok) { _, _ ->
                    ShizukuSettings.getPreferences().edit().putStringSet(KEY_START_ON_APP_PACKAGES, chosen).apply()
                }
                .setNegativeButton(android.R.string.cancel, null)
                .show()
        }
    }

    /** Offers the saved networks of the device, the connected one first, and turns the mode on with those chosen. */
    private fun chooseTrustedNetworks() {
        val context = requireContext()
        lifecycleScope.launch {
            val (current, saved, wireless) = withContext(Dispatchers.IO) {
                Triple(TrustedWifi.currentSsid(), TrustedWifi.savedNetworks(), SettingsHelper.isWirelessOn(context) == true)
            }
            if (!isAdded) return@launch
            if (!ShizukuStateMachine.isRunning()) {
                val message = context.getString(R.string.home_status_service_not_running, context.getString(R.string.service_name))
                SnackbarHelper.show(context, requireView(), message)
                return@launch
            }
            val trusted = ShizukuSettings.getTrustedNetworks()
            val names = (listOfNotNull(current) + (trusted + saved).sorted()).distinct()
            if (names.isEmpty()) {
                SnackbarHelper.show(context, requireView(), context.getString(R.string.home_check_no_wifi))
                return@launch
            }
            val chosen = (trusted.ifEmpty { setOfNotNull(current) }).toMutableSet()
            val labels = names.map { if (it == current) context.getString(R.string.settings_trusted_networks_connected, it) else it }
            lateinit var dialog: AlertDialog
            fun updateOk() { dialog.getButton(AlertDialog.BUTTON_POSITIVE).isEnabled = chosen.isNotEmpty() }
            dialog = AppAlertDialogBuilder(context)
                .setTitle(R.string.settings_trusted_networks)
                .setMultiChoiceItems(labels.toTypedArray(), BooleanArray(names.size) { names[it] in chosen }) { _, which, checked ->
                    if (checked) chosen += names[which] else chosen -= names[which]
                    updateOk()
                }
                .setPositiveButton(android.R.string.ok) { _, _ ->
                    val apply = {
                        TrustedWifi.setMode(TrustedWifi.Mode.TRUSTED, chosen.toSet())
                        findPreference<IntegerSimpleMenuPreference>(KEY_WIRELESS_MODE)!!.value = TrustedWifi.Mode.TRUSTED.ordinal
                    }
                    if (current == null || current in chosen || !wireless) apply() else warnStop(apply)
                }
                .setNegativeButton(android.R.string.cancel, null)
                .show()
            updateOk()
        }
    }

    private fun warnStartOnBoot() {
        val context = requireContext()
        if (!TrustedWifi.breaksStartOnBoot(context)) return
        AppAlertDialogBuilder(context)
            .setTitle(R.string.settings_start_on_boot)
            .setMessage(R.string.settings_keep_wireless_debugging_boot)
            .setPositiveButton(android.R.string.ok, null)
            .show()
    }

    private fun needsRestart(setting: String, newValue: Any? = null): Boolean {
        val env = AdbEnvironment.read(requireContext())
        return when (setting) {
            KEY_TCP_MODE -> env.copy(tcpMode = newValue as? Boolean ?: env.tcpMode).tcpModePending
            KEY_ADB_ROOT -> ShizukuSettings.isServerOverAdbRoot() != newValue
            KEY_TCP_PORT -> env.copy(tcpSetting = newValue as? Int ?: env.tcpSetting).tcpPortPending
            else -> false
        }
    }

    /**
     * Wireless debugging goes off right now. When nothing else keeps adbd alive, a server started over adb
     * stops with it: asks first. A yes stops the server on purpose, so the watchdog does not bring it back
     * against that choice, and then applies the change.
     */
    private fun warnStop(apply: () -> Unit) {
        val context = requireContext()
        val env = AdbEnvironment.read(context).copy(wirelessDebugging = true)
        // Root rights over adb keep the service apart from adbd.
        if (!ShizukuStateMachine.isRunning() || ShizukuSettings.isServerOverAdbRoot() || !env.stopsAdbServer(env.copy(wirelessDebugging = false))) return apply()
        AppAlertDialogBuilder(context)
            .setTitle(android.R.string.dialog_alert_title)
            .setMessage(R.string.settings_wireless_off_stops_service)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                ShizukuStateMachine.stopByUser()
                apply()
                TrustedWifi.leaveTrusted(context)
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    /** The icon of the setting, or the one for a restart while the setting waits for that. */
    private fun maybeGetRestartIcon(setting: String): Drawable? {
        val context = requireContext()
        if (!needsRestart(setting)) return context.getDrawable(
            when (setting) {
                KEY_TCP_MODE -> R.drawable.ic_symbol_lan
                KEY_TCP_PORT -> R.drawable.ic_symbol_tag
                else -> R.drawable.ic_symbol_key
            }
        )

        val icon = context.getDrawable(R.drawable.ic_server_restart)
        return tint(icon)
    }

    private fun tint(icon: Drawable?): Drawable? {
        val context = requireContext()
        val tintColor = TypedValue()
        context.theme.resolveAttribute(R.attr.colorOnSurfaceVariant, tintColor, true)
        icon?.mutate()?.setTint(tintColor.data)
        return icon
    }

    private fun promptStopTcp (applyChange: () -> Unit) {
        val context = requireContext()
        AppAlertDialogBuilder(context)
            .setTitle(android.R.string.dialog_alert_title)
            .setMessage(context.getString(R.string.settings_tcp_mode_dialog_close_port))
            .setPositiveButton(android.R.string.ok) { _, _ ->
                // Not in the scope of the screen: rebuilt meanwhile, it would leave the port closed and the setting on.
                CoroutineScope(Dispatchers.Main).launch {
                    tcpModePreference.apply {
                        isEnabled = false
                        summary = context.getString(R.string.settings_tcp_mode_closing_port)
                    }
                    AdbStarter.stopTcp(context, EnvironmentUtils.getAdbTcpPort())
                    if (EnvironmentUtils.getAdbTcpPort() <= 0) applyChange()
                    else tcpModePreference.apply {
                        // The port is still open: the setting stays as it was and can be tried again.
                        isEnabled = true
                        summary = context.getString(R.string.settings_tcp_mode_summary)
                    }
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun maybePromptRestart (setting: String, newValue: Any? = null, applyChange: () -> Unit) {
        val context = requireContext()
        if (!ShizukuStateMachine.isRunning() || !needsRestart(setting, newValue)) {
            applyChange()
            // Takes back a restart that still waits and is no longer needed. Without the service it is a start that waits,
            // or a restart under way. Both read the new setting.
            if (ShizukuStateMachine.isRunning()) ShizukuReceiverStarter.cancel(context)
        } else {
            val message = buildString {
                append(context.getString(R.string.settings_restart_dialog_message))
                if (setting == KEY_TCP_MODE)
                    append(context.getString(R.string.settings_restart_dialog_message_wifi_required))
            }

            AppAlertDialogBuilder(context)
            .setTitle(R.string.settings_restart_dialog_title)
            .setMessage(HtmlCompat.fromHtml(message))
            .setPositiveButton(android.R.string.ok) { _, _ ->
                applyChange()
                ShizukuReceiverStarter.start(context, true)
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
        }
    }

    private fun setStartOnBoot(on: Boolean) {
        val context = requireContext()
        ShizukuSettings.setStartOnBoot(context, on)
        // Nor may the one of this boot come up later, once there is Wi-Fi.
        if (!on && StartReason.isPending(StartReason.Reason.BOOT)) ShizukuReceiverStarter.cancel(context)
        startOnBootPreference.isChecked = ShizukuSettings.getStartOnBoot(context)
        syncBootReminder()
        if (on) (activity as? HomeActivity)?.askForPermissions(localNetwork = true, notifications = true)
        warnStartOnBoot()
    }

    private fun setWatchdog(on: Boolean) {
        ShizukuSettings.setWatchdog(requireContext(), on)
        watchdogPreference.isChecked = on
        if (on) askForNotifications()
    }

    private fun maybeToggleBatterySensitiveSetting (
        key: String,
        newValue: Boolean,
        onResult: (Boolean) -> Unit
    ) {
        val context = requireContext()
        if (!newValue || SettingsHelper.isIgnoringBatteryOptimizations(context) || EnvironmentUtils.isTelevision()) {
            onResult(true)
            return
        }
            
        lifecycleScope.launch {
            val result = suspendCancellableCoroutine<Boolean> { continuation ->
                batteryOptimizationContinuation = continuation
                // Set by "Fix": from then on the answer of the system dialog decides, not how the snackbar went away.
                var fixing = false
                SnackbarHelper.show(
                    context,
                    requireView(),
                    msg = context.getString(R.string.snackbar_battery_optimization_settings),
                    duration = 6000,
                    actionText = context.getString(R.string.snackbar_action_fix),
                    action = {
                        // Some devices have no such dialog: then the snackbar ends the wait as for a dismissal.
                        afterBattery = key
                        fixing = runCatching { SettingsHelper.requestIgnoreBatteryOptimizations(context, batteryOptimizationListener) }.isSuccess
                    },
                    onDismiss = { if (!fixing && continuation.isActive) continuation.resume(false) }
                )
            }
            onResult(result)
        }
    }

    private fun setupLocalePreference(languagePreference: ListPreference) {
        val localeTags = ShizukuLocales.LOCALES
        val displayLocaleTags = ShizukuLocales.DISPLAY_LOCALES

        languagePreference.entries = displayLocaleTags
        languagePreference.entryValues = localeTags

        AppLanguage.fromAndroid(requireContext(), localeTags.map { it.toString() })?.let { languagePreference.value = it }
        val currentLocaleTag = languagePreference.value
        val currentLocaleIndex = localeTags.indexOf(currentLocaleTag)
        val currentLocale = ShizukuSettings.getLocale()
        val directionMark = if (TextUtils.getLayoutDirectionFromLocale(currentLocale) == View.LAYOUT_DIRECTION_RTL) "\u200F" else "\u200E"
        val localizedLocales = mutableListOf<CharSequence>()

        for ((index, displayLocale) in displayLocaleTags.withIndex()) {
            if (index == 0) {
                localizedLocales.add(getString(R.string.follow_system))
                continue
            }

            val locale = Locale.forLanguageTag(displayLocale.toString())
            // Android has no name for some languages and shows the bare code instead.
            val knownName = MISSING_LANGUAGE_NAMES[locale.language]
            val localeName = knownName ?: if (!TextUtils.isEmpty(locale.script))
                locale.getDisplayScript(locale)
            else
                locale.getDisplayName(locale)

            val localizedLocaleName = knownName ?: if (!TextUtils.isEmpty(locale.script))
                locale.getDisplayScript(currentLocale)
            else
                locale.getDisplayName(currentLocale)

            localizedLocales.add(
                if (index != currentLocaleIndex) {
                    // Align every name with the app's direction, not with its own script.
                    "$directionMark$localeName<br><small>$directionMark$localizedLocaleName<small>".toHtml()
                } else {
                    localizedLocaleName
                }
            )
        }

        languagePreference.entries = localizedLocales.toTypedArray()

        languagePreference.summary = when {
            TextUtils.isEmpty(currentLocaleTag) || "SYSTEM" == currentLocaleTag -> {
                getString(R.string.follow_system)
            }
            currentLocaleIndex != -1 -> {
                val localizedLocale = localizedLocales[currentLocaleIndex]
                val newLineIndex = localizedLocale.indexOf('\n')
                if (newLineIndex == -1) {
                    localizedLocale.toString()
                } else {
                    localizedLocale.subSequence(0, newLineIndex).toString()
                }
            }
            else -> {
                ""
            }
        }
    }
}

// Languages without a name in Android's locale data.
private val MISSING_LANGUAGE_NAMES = mapOf("cak" to "Kaqchikel")

/** Cards, insets and edge effect shared by the settings screens. */
internal fun RecyclerView.applySettingsInsets() {
    addItemDecoration(SettingsCards(context))
    // The library ends a text after ten lines, which with large text cuts off warnings.
    addOnChildAttachStateChangeListener(object : RecyclerView.OnChildAttachStateChangeListener {
        override fun onChildViewAttachedToWindow(view: View) {
            view.findViewById<TextView>(android.R.id.summary)?.maxLines = Int.MAX_VALUE
        }

        override fun onChildViewDetachedFromWindow(view: View) = Unit
    })
    ViewCompat.setOnApplyWindowInsetsListener(this) { _, insets ->
        val systemBarsInsets = insets.getInsets(Type.systemBars() or Type.displayCutout())
        addItemSpacing(
            left = systemBarsInsets.left.toFloat(),
            right = systemBarsInsets.right.toFloat()
        )
        setPadding(
            paddingLeft,
            paddingTop,
            paddingRight,
            systemBarsInsets.bottom
        )
        insets
    }

    fixEdgeEffect()
}
