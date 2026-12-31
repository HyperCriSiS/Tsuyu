package moe.shizuku.manager.home

import moe.shizuku.manager.ShizukuSettings
import android.app.Dialog
import android.content.ActivityNotFoundException
import android.content.DialogInterface
import android.content.Intent
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.Network
import android.os.Build
import android.os.Bundle
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.RequiresApi
import androidx.appcompat.app.AlertDialog
import androidx.core.view.isVisible
import androidx.fragment.app.DialogFragment
import androidx.fragment.app.FragmentManager
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.lifecycleScope
import java.util.concurrent.Executors
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import moe.shizuku.manager.app.AppAlertDialogBuilder
import moe.shizuku.manager.R
import moe.shizuku.manager.adb.AdbMdns
import moe.shizuku.manager.adb.SEARCH_HINT_MS
import moe.shizuku.manager.adb.searchHint
import moe.shizuku.manager.databinding.AdbDialogBinding
import moe.shizuku.manager.starter.StarterActivity
import moe.shizuku.manager.utils.EnvironmentUtils
import moe.shizuku.manager.utils.SettingsHelper
import moe.shizuku.manager.utils.SettingsPage
import moe.shizuku.manager.utils.TrustedWifi
import moe.shizuku.manager.worker.AdbStartWorker

@RequiresApi(Build.VERSION_CODES.R)
class AdbDialogFragment : DialogFragment() {

    private lateinit var binding: AdbDialogBinding
    private lateinit var adbMdns: AdbMdns
    private val port = MutableLiveData<Int>()
    private var found = false
    private var wasOn = true

    // Without Wi-Fi Android turns wireless debugging off again at once, so it goes on anew when one comes.
    private val wifi = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            val context = context?.applicationContext ?: return
            wireless.execute { SettingsHelper.setWireless(context, true) }
            binding.root.post { binding.hint.isVisible = false }
        }
    }

    private val localNetworkPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) {
            // Discover either way; a denial only brings back the system picker.
            if (isAdded) adbMdns.start()
        }

    override fun onCreateDialog(savedInstanceState: Bundle?): Dialog {
        val context = requireContext()
        binding = AdbDialogBinding.inflate(layoutInflater)
        adbMdns = AdbMdns(context, AdbMdns.TLS_CONNECT, onEnded = { binding.root.post(::showHint) }) {
            port.postValue(it.second)
        }

        val builder = AppAlertDialogBuilder(context).apply {
            setTitle(R.string.dialog_adb_discovery)
            setView(binding.root)
            setNegativeButton(android.R.string.cancel, null)
            setPositiveButton(R.string.development_settings, null)
        }
        val dialog = builder.create()
        dialog.setCanceledOnTouchOutside(false)
        dialog.setOnShowListener { onDialogShow(dialog) }
        return dialog
    }

    override fun onDismiss(dialog: DialogInterface) {
        super.onDismiss(dialog)
        adbMdns.stop()
        val context = requireContext().applicationContext
        // Not registered if there was a Wi-Fi from the start.
        runCatching { context.getSystemService(ConnectivityManager::class.java).unregisterNetworkCallback(wifi) }
        wireless.execute {
            if (AdbStartWorker.turnsOffAfterSearch(found, wasOn)) SettingsHelper.setWireless(context, false)
            // With a port, the start decides.
            if (!found) ShizukuSettings.setWirelessOnForSearch(false)
        }
    }

    private fun onDialogShow(dialog: AlertDialog) {
        val context = dialog.context
        val permission = EnvironmentUtils.localNetworkPermission()
        if (permission != null && context.checkSelfPermission(permission) != PackageManager.PERMISSION_GRANTED) {
            localNetworkPermissionLauncher.launch(permission)
        } else {
            adbMdns.start()
        }
        val appContext = context.applicationContext
        wireless.execute {
            // As in the background: where Android hides the state, it counts as on only if it may stay on anywhere.
            // It may also be on from a search whose process ended before it could turn it off.
            wasOn = (SettingsHelper.isWirelessOn(appContext) ?: (TrustedWifi.mode() == TrustedWifi.Mode.ALWAYS)) &&
                !ShizukuSettings.getWirelessOnForSearch()
            if (!wasOn) TrustedWifi.onSearch()
            SettingsHelper.setWireless(appContext, true)
        }
        if (!TrustedWifi.isOnWifi(appContext)) {
            appContext.getSystemService(ConnectivityManager::class.java).registerNetworkCallback(AdbStartWorker.anyWifi(), wifi)
        }

        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            SettingsPage.Developer.HighlightWirelessDebugging.launch(context)
        }

        lifecycleScope.launch {
            delay(SEARCH_HINT_MS)
            showHint()
        }

        port.observe(this) {
            if (it > 65535 || it < 1) return@observe
            port.removeObservers(this)
            startAndDismiss(it)
        }
    }

    private fun showHint() {
        binding.hint.setText(searchHint(context ?: return) ?: return)
        binding.hint.isVisible = true
    }

    private fun startAndDismiss(port: Int) {
        found = true
        val intent = Intent(context, StarterActivity::class.java).apply {
            putExtra(StarterActivity.EXTRA_PORT, port)
        }
        requireContext().startActivity(intent)

        dismissAllowingStateLoss()
    }

    fun show(fragmentManager: FragmentManager) {
        if (fragmentManager.isStateSaved) return
        show(fragmentManager, javaClass.simpleName)
    }

    private companion object {
        // Turns wireless debugging on for a search and off again if no start follows. Both may have to ask the server.
        // One after another, also when this dialog is replaced by a new one, as when the screen is recreated.
        val wireless = Executors.newSingleThreadExecutor()
    }
}
