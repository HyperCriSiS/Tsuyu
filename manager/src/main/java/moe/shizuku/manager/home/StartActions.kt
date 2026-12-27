package moe.shizuku.manager.home

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.text.method.LinkMovementMethod
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.lifecycleScope
import moe.shizuku.manager.app.AppAlertDialogBuilder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.dropWhile
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import moe.shizuku.manager.R
import moe.shizuku.manager.ShizukuSettings
import moe.shizuku.manager.adb.AdbPairingTutorialActivity
import moe.shizuku.manager.adb.AdbStarter
import moe.shizuku.manager.receiver.ShizukuReceiverStarter
import moe.shizuku.manager.starter.Starter
import moe.shizuku.manager.ktx.toHtml
import moe.shizuku.manager.starter.StarterActivity
import moe.shizuku.manager.utils.EnvironmentUtils
import moe.shizuku.manager.utils.findListeningAdbTcpPort
import moe.shizuku.manager.utils.manualAdbPort
import moe.shizuku.manager.utils.isPortListening
import moe.shizuku.manager.utils.SettingsHelper
import moe.shizuku.manager.utils.ShizukuStateMachine
import rikka.core.content.asActivity
import rikka.core.util.ClipboardUtils

/** The ways to start the service, shared by the status card and the "Other ways" card. */
object StartActions {

    private const val ADB_DOWNLOAD = "https://developer.android.com/tools/releases/platform-tools"

    fun isWirelessSupported(): Boolean =
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.R ||
            EnvironmentUtils.isTelevision() ||
            EnvironmentUtils.getAdbTcpPort() > 0

    /**
     * Android 17 shows a prompt for every local network search without this permission, so a start
     * after a reboot would wait for the user. Not needed with root.
     */
    fun isLocalNetworkMissing(context: Context): Boolean =
        Build.VERSION.SDK_INT >= 37 && !isRootPreferred() && isWirelessSupported() &&
            context.checkSelfPermission(Manifest.permission.ACCESS_LOCAL_NETWORK) != PackageManager.PERMISSION_GRANTED

    /** Root unless the user started with adb before on a device that supports wireless debugging. */
    fun isRootPreferred(): Boolean =
        EnvironmentUtils.isRooted() &&
            (ShizukuSettings.getLastLaunchMode() != ShizukuSettings.LaunchMethod.ADB || !isWirelessSupported())

    /** Starts with the method that fits this device: root, else wireless debugging, else the adb command. */
    fun start(context: Context, scope: CoroutineScope) {
        when {
            isRootPreferred() -> startRoot(context)
            isWirelessSupported() -> startWireless(context, scope)
            else -> showAdbCommand(context)
        }
    }

    fun startRoot(context: Context) {
        context.startActivity(Intent(context, StarterActivity::class.java).apply {
            putExtra(StarterActivity.EXTRA_IS_ROOT, true)
        })
    }

    fun startWireless(context: Context, scope: CoroutineScope) {
        if (ShizukuStateMachine.get() == ShizukuStateMachine.State.STARTING) {
            Toast.makeText(context, context.getString(R.string.toast_shizuku_already_starting), Toast.LENGTH_SHORT).show()
            return
        }

        // At once: ended later, a start that is searching would turn wireless debugging off again below this one.
        ShizukuReceiverStarter.cancel(context)

        val fm = context.asActivity<FragmentActivity>().supportFragmentManager
        scope.launch {
            val tcpMode = ShizukuSettings.getTcpMode()
            val adbWasEnabled = SettingsHelper.isAdbEnabled(context)
            val tcpPort = manualAdbPort(
                tcpMode = tcpMode,
                findListener = { findListeningAdbTcpPort() },
                // Off the main thread: on Android 18 only the server can do this, and it may hang.
                ensureEnabled = {
                    withContext(Dispatchers.IO) {
                        SettingsHelper.enableAdb(context)
                        SettingsHelper.isAdbEnabled(context)
                    }
                },
                afterEnable = {
                    // A stale property can survive reboot. Give a newly enabled adbd time to start.
                    EnvironmentUtils.getAdbTcpPort().takeIf {
                        it <= 0 || !EnvironmentUtils.isTlsSupported() ||
                            isPortListening(it, waitMs = if (adbWasEnabled) 0 else 2_000)
                    } ?: -1
                }
            )
            if (fm.isStateSaved || fm.isDestroyed) return@launch
            if (tcpPort == null) {
                WadbEnableUsbDebuggingDialogFragment().show(fm)
                return@launch
            }

            // Wireless debugging exists since Android 11, and only there a search is asked for.
            fun searchWireless() {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) AdbDialogFragment().show(fm)
            }

            // If ADB is NOT listening to a TCP port and the device doesn't support TLS, inform the user
            if (tcpPort <= 0 && !EnvironmentUtils.isTlsSupported()) {
                WadbNotEnabledDialogFragment().show(fm)
            // If ADB IS NOT listening to a TCP port but the device supports TLS, start mDns discovery
            } else if (tcpPort <= 0) {
                searchWireless()
            // If ADB IS listening to a TCP port but the user wants TLS instead, start mDns discovery.
            // Close the port only right after the user turned TCP mode off, not one opened by others.
            } else if (!tcpMode) {
                if (ShizukuSettings.getCloseTcpPort()) launch {
                    AdbStarter.stopTcp(context, tcpPort)
                }
                searchWireless()
            // Otherwise ADB IS listening to a TCP port and the user wants to keep it open. Start Shizuku via TCP
            } else {
                context.startActivity(Intent(context, StarterActivity::class.java).apply {
                    putExtra(StarterActivity.EXTRA_PORT, tcpPort)
                })
            }
        }
    }

    fun pair(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return
        if (EnvironmentUtils.isTelevision()) {
            context.showAccessibilityDialog()
        } else if ((context.display?.displayId ?: -1) > 0 || ShizukuSettings.getLegacyPairing()) {
            // Running in a multi-display environment (e.g., Windows Subsystem for Android),
            // pairing dialog can be displayed simultaneously with Shizuku.
            // Input from notification is harder to use under this situation.
            AdbPairDialogFragment().show(context.asActivity<FragmentActivity>().supportFragmentManager)
        } else {
            context.startActivity(Intent(context, AdbPairingTutorialActivity::class.java))
        }
    }

    fun showAdbCommand(context: Context) {
        val dialog = AppAlertDialogBuilder(context)
            .setTitle(R.string.home_other_computer)
            .setMessage(context.getString(R.string.start_computer_steps, Starter.adbCommand, ADB_DOWNLOAD).toHtml())
            .setPositiveButton(R.string.home_adb_dialog_view_command_copy_button, null)
            .setNegativeButton(android.R.string.cancel, null)
            .setNeutralButton(R.string.home_adb_dialog_view_command_button_send) { _, _ ->
                val send = Intent(Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    putExtra(Intent.EXTRA_TEXT, Starter.adbCommand)
                }
                context.startActivity(Intent.createChooser(send, context.getString(R.string.home_adb_dialog_view_command_button_send)))
            }
            .show()
        dialog.findViewById<TextView>(android.R.id.message)?.movementMethod = LinkMovementMethod.getInstance()
        // Copying leaves the steps on the screen. They go away once the service runs.
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            if (ClipboardUtils.put(context, Starter.adbCommand)) {
                Toast.makeText(context, context.getString(R.string.toast_copied_to_clipboard), Toast.LENGTH_SHORT).show()
            }
        }
        val started = context.asActivity<FragmentActivity>().lifecycleScope.launch {
            ShizukuStateMachine.asFlow().dropWhile { it == ShizukuStateMachine.State.RUNNING }
                .first { it == ShizukuStateMachine.State.RUNNING }
            dialog.dismiss()
        }
        dialog.setOnDismissListener { started.cancel() }
    }

    fun confirmStop(context: Context) {
        if (!ShizukuStateMachine.isRunning()) return
        AppAlertDialogBuilder(context)
            .setMessage(R.string.dialog_stop_message)
            .setPositiveButton(android.R.string.ok) { _, _ -> ShizukuStateMachine.stopByUser() }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }
}
