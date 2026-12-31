package moe.shizuku.manager.home

import android.annotation.SuppressLint
import android.app.Application
import android.app.Dialog
import android.content.ActivityNotFoundException
import android.content.DialogInterface
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build.VERSION_CODES
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.view.LayoutInflater
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.RequiresApi
import androidx.appcompat.app.AlertDialog
import androidx.core.view.isVisible
import androidx.core.widget.doAfterTextChanged
import androidx.fragment.app.DialogFragment
import androidx.fragment.app.FragmentManager
import androidx.fragment.app.viewModels
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.viewModelScope
import moe.shizuku.manager.app.AppAlertDialogBuilder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import moe.shizuku.manager.R
import moe.shizuku.manager.ShizukuSettings
import moe.shizuku.manager.adb.*
import moe.shizuku.manager.databinding.AdbPairDialogBinding
import moe.shizuku.manager.utils.ActivityLog
import moe.shizuku.manager.utils.EnvironmentUtils
import moe.shizuku.manager.utils.SettingsHelper
import moe.shizuku.manager.utils.SettingsPage
import java.net.ConnectException
import java.net.SocketTimeoutException

@RequiresApi(VERSION_CODES.R)
class AdbPairDialogFragment : DialogFragment() {

    private lateinit var binding: AdbPairDialogBinding
    private var paired = false

    // Owned by this dialog: each one starts without an old result, and closing it ends discovery and pairing.
    private val viewModel: ViewModel by viewModels()

    private val localNetworkPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) {
            if (isAdded) viewModel.startDiscovery(restart = it)
        }

    override fun onCreateDialog(savedInstanceState: Bundle?): Dialog {
        val context = requireContext()
        binding = AdbPairDialogBinding.inflate(LayoutInflater.from(context))

        val builder = AppAlertDialogBuilder(context).apply {
            setTitle(R.string.dialog_adb_pairing_title)
            setView(binding.root)
            setNegativeButton(android.R.string.cancel, null)
            setPositiveButton(android.R.string.ok, null)
            setNeutralButton(R.string.development_settings, null)
        }
        val dialog = builder.create()
        dialog.setCanceledOnTouchOutside(false)
        dialog.setOnShowListener { onDialogShow(dialog) }
        return dialog
    }

    private fun onDialogShow(dialog: AlertDialog) {
        // Android 16+ needs this permission before mDNS discovery returns results.
        val permission = EnvironmentUtils.localNetworkPermission()
        if (permission != null &&
            requireContext().checkSelfPermission(permission) != PackageManager.PERMISSION_GRANTED
        ) {
            localNetworkPermissionLauncher.launch(permission)
        } else {
            viewModel.startDiscovery()
        }

        binding.pairingCode.editText!!.doAfterTextChanged {
            binding.pairingCode.error = null
        }

        binding.pairingCode.error = null

        dialog.getButton(AlertDialog.BUTTON_POSITIVE).isVisible = false

        dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener {
            SettingsHelper.launchOrHighlightWirelessDebugging(it.context)
        }

        lifecycleScope.launch {
            delay(SEARCH_HINT_MS)
            showHint()
        }
        viewModel.searchEnded.observe(this) { showHint() }

        // Keep the address of the displayed result even if another discovery is pending.
        var displayedHost: String? = null
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val host = displayedHost ?: return@setOnClickListener
            val context = it.context
            val port = try {
                binding.port.editText!!.text.toString().trim().toInt()
            } catch (e: Exception) {
                -1
            }
            if (port > 65535 || port < 1) {
                binding.port.isVisible = true
                binding.port.error = context.getString(R.string.dialog_adb_invalid_port)
                return@setOnClickListener
            }

            val password = binding.pairingCode.editText!!.text.toString().trim()

            viewModel.run(host, port, password)
        }

        viewModel.endpoint.observe(this) { (host, port) ->
            displayedHost = host.takeIf { port > 0 && it.isNotBlank() }
            if (displayedHost == null) {
                dialog.setTitle(R.string.dialog_adb_pairing_discovery)
                binding.text1.isVisible = true
                binding.pairingCode.isVisible = false
                binding.port.editText!!.setText(port.toString())
                dialog.getButton(AlertDialog.BUTTON_POSITIVE).isVisible = false
                dialog.getButton(AlertDialog.BUTTON_NEUTRAL).isVisible = true
            } else {
                dialog.setTitle(R.string.dialog_adb_pairing_title)
                binding.text1.isVisible = false
                binding.hint.isVisible = false
                binding.pairingCode.isVisible = true
                binding.port.editText!!.setText(port.toString())
                dialog.getButton(AlertDialog.BUTTON_POSITIVE).isVisible = true
                dialog.getButton(AlertDialog.BUTTON_NEUTRAL).isVisible = false
            }
        }
    }

    override fun onActivityCreated(savedInstanceState: Bundle?) {
        super.onActivityCreated(savedInstanceState)

        val context = requireContext()
        // The last step is about the notification. Here the field for the code appears in this dialog.
        binding.text1.text = getString(R.string.dialog_adb_pairing_message).substringBeforeLast('\n')
        showWhatToDo()

        viewModel.result.observe(this) {
            if (it == null) {
                paired = true
                dismissAllowingStateLoss()
            } else {
                when (it) {
                    is ConnectException, is SocketTimeoutException -> {
                        // The port field is hidden while its value is fine.
                        binding.pairingCode.error = context.getString(R.string.cannot_connect_port)
                    }
                    is AdbInvalidPairingCodeException -> {
                        binding.pairingCode.error = context.getString(R.string.paring_code_is_wrong)
                    }
                    is AdbKeyException -> {
                        Toast.makeText(context, context.getString(R.string.adb_error_key_store), Toast.LENGTH_LONG)
                            .apply { setGravity(Gravity.CENTER, 0, 0) }.show()
                    }
                    else -> {
                        binding.pairingCode.error = context.getString(R.string.notification_adb_pairing_failed_title)
                    }
                }
            }
        }
    }

    private fun showHint() {
        // Without split screen, the dialog says already what to do first.
        val hint = searchHint(requireContext()) ?: R.string.search_hint_pairing.takeIf { binding.text1.isVisible } ?: return
        binding.hint.setText(hint)
        // Not needed once the code is asked for.
        binding.hint.isVisible = !binding.pairingCode.isVisible
    }

    override fun onMultiWindowModeChanged(isInMultiWindowMode: Boolean) {
        super.onMultiWindowModeChanged(isInMultiWindowMode)
        showWhatToDo()
    }

    /** The split screen comes first, and may be opened or closed while this dialog is there. */
    private fun showWhatToDo() {
        val dialog = dialog ?: return
        val inMultiScreenOrDisplay = (requireActivity().isInMultiWindowMode
                || (requireActivity().window?.decorView?.display?.displayId ?: -1) > 0)
        // Not next to the field for the code.
        val searching = inMultiScreenOrDisplay && !binding.pairingCode.isVisible

        binding.text1.isVisible = searching
        binding.text2.isVisible = !inMultiScreenOrDisplay
        dialog.setTitle(if (searching) R.string.dialog_adb_pairing_discovery else R.string.dialog_adb_pairing_title)
    }

    override fun onDismiss(dialog: DialogInterface) {
        super.onDismiss(dialog)
        // Not when the guide is only built anew, as for the split screen: the dialog comes back then.
        if (paired || !isStateSaved) (activity as? AdbPairingTutorialActivity)?.onPairingDialogClosed(paired)
    }

    fun show(fragmentManager: FragmentManager) {
        if (fragmentManager.isStateSaved) return
        show(fragmentManager, javaClass.simpleName)
    }

    override fun getDialog(): AlertDialog? {
        return super.getDialog() as AlertDialog?
    }
}

@SuppressLint("NewApi")
class ViewModel(application: Application) : AndroidViewModel(application) {

    private val appContext = getApplication<Application>().applicationContext

    private val _result = MutableLiveData<Throwable?>()
    val result = _result as LiveData<Throwable?>

    private val _endpoint = MutableLiveData<Pair<String, Int>>()
    val endpoint: LiveData<Pair<String, Int>> = _endpoint

    private val _searchEnded = MutableLiveData<Unit>()

    /** Android ended the search, as after a "no" to its device picker. */
    val searchEnded: LiveData<Unit> = _searchEnded

    private val adbMdns = AdbMdns(appContext, AdbMdns.TLS_PAIRING, onEnded = { _searchEnded.postValue(Unit) }) {
        _endpoint.postValue(it)
    }

    // Restart after a grant: a search begun without the permission may never return results.
    fun startDiscovery(restart: Boolean = false) {
        if (restart) adbMdns.stop()
        adbMdns.start()
    }

    private var job: Job? = null

    fun run(host: String, port: Int, password: String) {
        if (job?.isActive == true) return
        job = viewModelScope.launch(Dispatchers.IO) {
            val key = try {
                AdbKey(PreferenceAdbKeyStore(ShizukuSettings.getPreferences()), "shizuku", forPairing = true)
            } catch (e: Throwable) {
                e.printStackTrace()
                onPaired(AdbKeyException(e))
                return@launch
            }

            val result = runCatching {
                AdbPairingClient(host, port, password, key).use { it.start() }
            }
            // Closing the dialog cancels, which is no outcome.
            ensureActive()
            result.onFailure {
                onPaired(it)
                it.printStackTrace()
            }.onSuccess {
                onPaired(if (it) null else AdbException("Pairing rejected"))
            }
        }
    }

    private fun onPaired(error: Throwable?) {
        ActivityLog.addPairing(error == null, error)
        _result.postValue(error)
    }

    override fun onCleared() {
        super.onCleared()
        adbMdns.stop()
    }
}
