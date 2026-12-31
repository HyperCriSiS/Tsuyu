package moe.shizuku.manager.settings

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import androidx.core.net.toUri
import android.os.Build
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.provider.Settings
import android.security.advancedprotection.AdvancedProtectionManager
import android.widget.Toast
import androidx.core.app.NotificationManagerCompat
import androidx.fragment.app.Fragment
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import java.text.SimpleDateFormat
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.core.content.ContextCompat
import androidx.preference.Preference
import androidx.preference.PreferenceCategory
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.color.MaterialColors
import androidx.preference.PreferenceFragmentCompat
import moe.shizuku.manager.BuildConfig
import moe.shizuku.manager.R
import moe.shizuku.manager.ShizukuSettings
import moe.shizuku.manager.app.AppAlertDialogBuilder
import moe.shizuku.manager.app.AppBarFragmentActivity
import moe.shizuku.manager.home.StartActions
import moe.shizuku.manager.utils.ActivityLog
import moe.shizuku.manager.utils.AdbEnvironment
import moe.shizuku.manager.utils.Diagnostics
import moe.shizuku.manager.utils.Diagnostics.Id
import moe.shizuku.manager.utils.Diagnostics.Status
import moe.shizuku.manager.utils.Diagnostics.Transport
import moe.shizuku.manager.utils.Diagnostics.Vendor
import moe.shizuku.manager.utils.EnvironmentUtils
import moe.shizuku.manager.utils.SettingsHelper
import moe.shizuku.manager.utils.SettingsPage
import moe.shizuku.manager.utils.ShizukuStateMachine
import moe.shizuku.manager.utils.TrustedWifi
import moe.shizuku.manager.utils.UsbDefault
import moe.shizuku.manager.utils.UserHandleCompat
import rikka.core.util.ClipboardUtils
import rikka.shizuku.Shizuku

class DiagnosticsActivity : AppBarFragmentActivity() {

    override fun createFragment(): Fragment = DiagnosticsFragment()
}

class DiagnosticsFragment : PreferenceFragmentCompat() {

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        preferenceScreen = preferenceManager.createPreferenceScreen(requireContext())
    }

    override fun onCreateRecyclerView(inflater: LayoutInflater, parent: ViewGroup, savedInstanceState: Bundle?): RecyclerView =
        super.onCreateRecyclerView(inflater, parent, savedInstanceState).apply { applySettingsInsets() }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        // Reads everything again on every return to this screen and when the service starts or stops.
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.RESUMED) { ShizukuStateMachine.asFlow().collect { read() } }
        }
    }

    private suspend fun read() {
        val context = requireContext()
        // The environment may probe a port, which must not block the main thread.
        val (adb, usb, wireless) = withContext(Dispatchers.IO) {
            UsbDefault.refresh()
            Triple(AdbEnvironment.readForWifi(context), SettingsHelper.isUsbOn(context), SettingsHelper.isWirelessOn(context))
        }
        refresh(adb.copy(usbDebugging = usb == true, wirelessDebugging = wireless == true), usbKnown = usb != null, wirelessKnown = wireless != null)
    }

    private fun refresh(adb: AdbEnvironment, usbKnown: Boolean, wirelessKnown: Boolean) {
        val context = context ?: return
        preferenceScreen.removeAll()
        // Same structure as the settings screen, so the theme styles the rows as cards.
        preferenceScreen.addPreference(Preference(context, null, 0, R.style.Preference_Rikka_Material3_Empty))
        val screen = PreferenceCategory(context).also {
            preferenceScreen.addPreference(it)
            it.setTitle(R.string.tab_status)
        }
        val input = read(context, adb).copy(usbKnown = usbKnown, wirelessKnown = wirelessKnown)
        val checks = Diagnostics.evaluate(input)
        for (check in checks) {
            val title = title(context, check.id, input)
            screen.addPreference(Preference(context).apply {
                isIconSpaceReserved = true
                icon = goldIcon(context, if (check.status == Status.OK) R.drawable.ic_check_circle_24 else R.drawable.ic_warning_24)
                this.title = title
                if (check.status != Status.OK) hint(check.id, input)?.let { setSummary(it) }
                val action = action(check.id).takeUnless { check.id == Id.START_ON_BOOT && input.wirelessNeeded }
                val alwaysOpen = check.id == Id.USB_DEBUGGING || check.id == Id.WIRELESS_DEBUGGING
                if (action != null && (check.status != Status.OK || alwaysOpen)) setOnPreferenceClickListener { action(context); true }
            })
        }
        Diagnostics.vendor(Build.MANUFACTURER)?.let { vendor ->
            screen.addPreference(Preference(context).apply {
                isIconSpaceReserved = true
                setTitle(R.string.diagnostics_device)
                setSummary(vendorHint(vendor))
            })
        }
        screen.addPreference(Preference(context).apply {
            icon = goldIcon(context, R.drawable.ic_copy)
            setTitle(R.string.diagnostics_report)
            setOnPreferenceClickListener { showReport(context, input.transport, checks); true }
        })
    }

    /** Shows what the report says before it goes anywhere. */
    private fun showReport(context: Context, transport: Transport?, checks: List<Diagnostics.Check>) {
        val header = listOf(
            "Tsuyu ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE}), running: ${transport ?: "no"}",
            "Android ${Build.VERSION.RELEASE} (SDK ${Build.VERSION.SDK_INT}), security patch ${Build.VERSION.SECURITY_PATCH}",
            "${Build.MANUFACTURER} ${Build.MODEL}, ${Build.DISPLAY}",
        )
        val time = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.ROOT)
        val report = Diagnostics.report(header, checks, ShizukuSettings.getPreferences().all, ActivityLog.entries()) { time.format(it) }
        AppAlertDialogBuilder(context)
            .setTitle(R.string.diagnostics_title)
            .setMessage(context.getString(R.string.diagnostics_report_note) + "\n\n" + report)
            .setPositiveButton(R.string.home_adb_dialog_view_command_copy_button) { _, _ ->
                if (ClipboardUtils.put(context, report)) Toast.makeText(context, R.string.diagnostics_report_copied, Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .setNeutralButton(R.string.home_adb_dialog_view_command_button_send) { _, _ ->
                val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, report)
                startActivity(Intent.createChooser(send, null))
            }
            .show()
    }

    private fun read(context: Context, adb: AdbEnvironment): Diagnostics.Input {
        val running = ShizukuStateMachine.isRunning()
        val env = adb.let {
            if (running) it.copy(root = runCatching { Shizuku.getUid() == 0 && !ShizukuSettings.isServerOverAdbRoot() }.getOrDefault(it.root)) else it
        }
        val bootSupported = UserHandleCompat.myUserId() == 0 &&
            (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R || EnvironmentUtils.isTelevision() || EnvironmentUtils.isRooted())
        return Diagnostics.Input(
            developerOptions = Settings.Global.getInt(context.contentResolver, Settings.Global.DEVELOPMENT_SETTINGS_ENABLED, 0) == 1,
            env = env,
            wirelessSupported = StartActions.isWirelessSupported(),
            tlsSupported = EnvironmentUtils.isTlsSupported(),
            onWifi = TrustedWifi.isOnWifi(context),
            // Tsuyu does not ask for the exemption on a TV, so it is not missing there.
            batteryExempt = SettingsHelper.isIgnoringBatteryOptimizations(context) || EnvironmentUtils.isTelevision(),
            notifications = NotificationManagerCompat.from(context).areNotificationsEnabled(),
            localNetwork = EnvironmentUtils.localNetworkPermission()
                ?.takeIf { Build.VERSION.SDK_INT >= 37 && StartActions.isWirelessSupported() }
                ?.let { context.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED },
            startOnBoot = ShizukuSettings.getStartOnBoot(context).takeIf { bootSupported },
            transport = if (running) Diagnostics.transport(env) else null,
            wirelessNeeded = TrustedWifi.breaksStartOnBoot(context),
            usbSwitches = UsbDefault.switches(),
            advancedProtection = Build.VERSION.SDK_INT >= Build.VERSION_CODES.BAKLAVA &&
                context.getSystemService(AdvancedProtectionManager::class.java)?.isAdvancedProtectionEnabled == true,
        )
    }

    private fun goldIcon(context: Context, res: Int) =
        ContextCompat.getDrawable(context, res)!!.mutate().apply { setTint(MaterialColors.getColor(context, R.attr.goldColor, 0)) }

    private fun title(context: Context, id: Id, input: Diagnostics.Input): String = when (id) {
        Id.DEVELOPER_OPTIONS -> context.getString(R.string.development_settings)
        Id.USB_DEBUGGING -> context.getString(R.string.diagnostics_usb_debugging)
        Id.WIRELESS_DEBUGGING -> context.getString(R.string.diagnostics_wireless_debugging)
        Id.WIFI -> context.getString(if (input.onWifi) R.string.home_check_wifi else R.string.home_check_no_wifi)
        Id.USB_DEFAULT -> context.getString(R.string.diagnostics_usb_default)
        Id.BATTERY -> context.getString(R.string.diagnostics_battery)
        Id.NOTIFICATIONS -> context.getString(R.string.diagnostics_notifications)
        Id.LOCAL_NETWORK -> context.getString(R.string.diagnostics_local_network)
        Id.START_ON_BOOT -> context.getString(
            if (ShizukuSettings.getStartOnBoot(context)) R.string.settings_start_on_boot else R.string.diagnostics_start_on_boot_off)
        Id.ADVANCED_PROTECTION -> context.getString(R.string.diagnostics_advanced_protection)
        Id.SERVICE -> input.transport?.let {
            context.getString(R.string.diagnostics_service_running, context.getString(when (it) {
                Transport.ROOT -> R.string.diagnostics_transport_root
                Transport.TCP -> R.string.diagnostics_transport_tcp
                Transport.WIRELESS -> R.string.diagnostics_wireless_debugging
                Transport.USB -> R.string.diagnostics_usb_debugging
            }))
        } ?: context.getString(R.string.home_status_service_not_running, context.getString(R.string.app_name))
    }

    private fun hint(id: Id, input: Diagnostics.Input): Int? = when (id) {
        Id.DEVELOPER_OPTIONS -> R.string.diagnostics_hint_developer
        Id.USB_DEBUGGING -> R.string.diagnostics_hint_usb
        Id.WIRELESS_DEBUGGING -> R.string.diagnostics_hint_wireless
        Id.WIFI -> R.string.home_check_no_wifi_summary
        Id.USB_DEFAULT -> R.string.diagnostics_hint_usb_default
        Id.BATTERY -> R.string.diagnostics_hint_battery
        Id.NOTIFICATIONS -> R.string.diagnostics_hint_notifications
        Id.LOCAL_NETWORK -> R.string.home_check_local_network_summary
        Id.START_ON_BOOT -> if (input.wirelessNeeded) R.string.settings_keep_wireless_debugging_boot else R.string.diagnostics_hint_boot
        Id.ADVANCED_PROTECTION -> R.string.diagnostics_hint_advanced_protection
        Id.SERVICE -> R.string.diagnostics_hint_service
    }

    private fun action(id: Id): ((Context) -> Unit)? = when (id) {
        // Only a warning leads there, and off they do not open: Android closes their page again.
        Id.DEVELOPER_OPTIONS -> SettingsPage.DeviceInfo::launch
        Id.USB_DEBUGGING -> SettingsPage.Developer.HighlightUsbDebugging::launch
        Id.WIRELESS_DEBUGGING -> SettingsPage.Developer.WirelessDebugging::launch
        Id.WIFI -> SettingsPage.InternetPanel::launch
        // Only the running server can change it.
        Id.USB_DEFAULT -> { c -> if (ShizukuStateMachine.isRunning()) confirmUsbDefault(c) else SettingsPage.Developer.HighlightUsbConfiguration.launch(c) }
        Id.BATTERY -> { c -> runCatching { SettingsHelper.requestIgnoreBatteryOptimizations(c) } }
        // One of the two is missing.
        Id.START_ON_BOOT -> { c -> action(if (SettingsHelper.isIgnoringBatteryOptimizations(c)) Id.LOCAL_NETWORK else Id.BATTERY)?.invoke(c) }
        Id.NOTIFICATIONS -> SettingsPage.Notifications.NotificationSettings::launch
        Id.LOCAL_NETWORK -> { c ->
            c.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, "package:${c.packageName}".toUri()))
        }
        Id.ADVANCED_PROTECTION, Id.SERVICE -> null
    }

    private fun confirmUsbDefault(context: Context) {
        AppAlertDialogBuilder(context)
            .setTitle(R.string.diagnostics_usb_default)
            .setMessage(R.string.usb_default_change_message)
            .setPositiveButton(R.string.usb_default_change) { _, _ -> UsbDefault.turnOff(context.applicationContext) }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun vendorHint(vendor: Vendor): Int = when (vendor) {
        Vendor.XIAOMI -> R.string.diagnostics_vendor_xiaomi
        Vendor.SAMSUNG -> R.string.diagnostics_vendor_samsung
        Vendor.HUAWEI -> R.string.diagnostics_vendor_huawei
        Vendor.OPPO -> R.string.diagnostics_vendor_oppo
        Vendor.VIVO -> R.string.diagnostics_vendor_vivo
        Vendor.TRANSSION -> R.string.diagnostics_vendor_transsion
    }
}
