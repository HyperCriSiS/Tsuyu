package moe.shizuku.manager.home

import kotlinx.coroutines.withContext
import kotlinx.coroutines.Dispatchers
import android.provider.DocumentsContract
import android.app.NotificationManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.DialogInterface
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.Manifest
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.result.contract.ActivityResultContracts
import android.os.Process
import android.text.method.LinkMovementMethod
import android.view.LayoutInflater
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.widget.Toast
import androidx.activity.viewModels
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.withStarted
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.appbar.AppBarLayout
import moe.shizuku.manager.app.AppAlertDialogBuilder
import androidx.appcompat.app.AlertDialog
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.snackbar.Snackbar
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import moe.shizuku.manager.BuildConfig
import moe.shizuku.manager.R
import moe.shizuku.manager.ShizukuSettings
import moe.shizuku.manager.adb.AdbPairingService
import moe.shizuku.manager.app.AppBarActivity
import moe.shizuku.manager.app.SnackbarHelper
import moe.shizuku.manager.databinding.AboutDialogBinding
import moe.shizuku.manager.databinding.HomeActivityBinding
import moe.shizuku.manager.home.showAccessibilityDialog
import moe.shizuku.manager.ktx.toHtml
import androidx.core.view.doOnLayout
import androidx.core.view.isVisible
import moe.shizuku.manager.management.AppsViewModel
import moe.shizuku.manager.settings.SettingsFragment
import moe.shizuku.manager.settings.showRestore
import moe.shizuku.manager.utils.Backup
import moe.shizuku.manager.utils.ApkSigner
import moe.shizuku.manager.utils.ApkUtils.signingKeyFilename
import moe.shizuku.manager.utils.AppIconCache
import moe.shizuku.manager.utils.CustomTabsHelper
import moe.shizuku.manager.utils.EnvironmentUtils
import moe.shizuku.manager.utils.SettingsHelper
import moe.shizuku.manager.utils.ShizukuStateMachine
import moe.shizuku.manager.utils.UpdateHelper
import moe.shizuku.manager.utils.UsageInsight
import moe.shizuku.manager.utils.UserHandleCompat
import moe.shizuku.manager.utils.tryToOpen
import moe.shizuku.manager.worker.AdbStartWorker
import moe.shizuku.manager.worker.UpdateCheckWorker
import rikka.core.content.asActivity
import rikka.core.ktx.unsafeLazy
import rikka.lifecycle.Status
import rikka.recyclerview.addEdgeSpacing
import rikka.recyclerview.addItemSpacing
import rikka.recyclerview.fixEdgeEffect
import rikka.shizuku.Shizuku

abstract class HomeActivity : AppBarActivity() {

    private val homeModel: HomeViewModel by viewModels()

    // Whether a tap of the user led to the question that is open.
    private var askedByTap = false

    private val permissionRequest = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { granted ->
        // After a second refusal Android no longer shows the prompt; the app settings are the only way left. The question
        // on opening never leads there: it comes back every time, and Android gives the same answer after "Back".
        if (askedByTap && granted[Manifest.permission.ACCESS_LOCAL_NETWORK] == false &&
            !shouldShowRequestPermissionRationale(Manifest.permission.ACCESS_LOCAL_NETWORK)) {
            startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null)))
        }
        updateTabs()
        // The question paused this screen, also if Android answered it without showing it, and that took the hint away.
        homeModel.checkBatteryOptimization()
    }

    /**
     * Asks for what is missing: the local network, which a start after a reboot needs on Android 17 to run without
     * a prompt, and notifications, the only way to hear of something that failed in the background.
     */
    fun askForPermissions(localNetwork: Boolean = false, notifications: Boolean = false, tapped: Boolean = true) {
        askedByTap = tapped
        val missing = listOfNotNull(
            Manifest.permission.ACCESS_LOCAL_NETWORK.takeIf { localNetwork && StartActions.isLocalNetworkMissing(this) },
            NOTIFICATIONS.takeIf { notifications && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED },
        )
        if (missing.isNotEmpty()) permissionRequest.launch(missing.toTypedArray())
    }

    // A hidden copy signs its own updates and gets the key for that from the file saved while hiding.
    private val signingKeyImport = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@registerForActivityResult
        lifecycleScope.launch {
            // The file may come from the network. Null if it is not the key of this app.
            val deleted = withContext(Dispatchers.IO) {
                if (runCatching { contentResolver.openInputStream(uri)!!.use(ApkSigner::importKey) }.isFailure) null
                // Whoever reads the file can sign an update of this app.
                else runCatching { DocumentsContract.deleteDocument(contentResolver, uri) }.getOrDefault(false)
            }
            val text = when (deleted) {
                null -> getString(R.string.stealth_key_mismatch)
                true -> getString(R.string.stealth_key_deleted)
                false -> getString(R.string.stealth_key_delete, signingKeyFilename())
            }
            Toast.makeText(this@HomeActivity, text, Toast.LENGTH_LONG).show()
            if (deleted != null) UpdateHelper.update()
        }
    }

    private fun askForSigningKey() {
        AppAlertDialogBuilder(this)
            .setMessage(getString(R.string.stealth_key_needed, signingKeyFilename()))
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(android.R.string.ok) { _, _ -> tryToOpen { signingKeyImport.launch(arrayOf("*/*")) } }
            .show()
    }

    private val restoreFolder = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri == null) return@registerForActivityResult
        Backup.setFolder(this, uri)
        showRestore(this)
    }

    // After a reinstall or on a new device Android's backup brings back where the backups are, but not the access.
    private fun offerRestore() {
        if (!ShizukuStateMachine.isRunning() || isFinishing || !Backup.takeRestoreOffer(this)) return
        AppAlertDialogBuilder(this)
            .setMessage(R.string.backup_restore_offer)
            .setPositiveButton(android.R.string.ok) { _, _ -> tryToOpen { restoreFolder.launch(Backup.folderDocument()) } }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    // Once, after the first start this screen sees, unless the device can't start Tsuyu on boot. A root start
    // stands in for the root check of the settings, which may block. Only the main user starts Tsuyu.
    private fun offerStartOnBoot() {
        if (UserHandleCompat.myUserId() > 0) return
        val supported = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R || EnvironmentUtils.isTelevision() ||
            ShizukuSettings.getLastLaunchMode() == ShizukuSettings.LaunchMethod.ROOT
        if (!ShizukuStateMachine.isRunning() || isFinishing || !supported || !ShizukuSettings.takeStartOnBootOffer(this)) return
        SnackbarHelper.show(this, binding.root, getString(R.string.start_on_boot_offer), duration = 10_000,
            actionText = getString(R.string.enable),
            // Named: a lambda after the parentheses would be onDismiss, and run without a tap.
            action = {
                binding.bottomNav.selectedItemId = R.id.tab_settings
                supportFragmentManager.executePendingTransactions()
                (supportFragmentManager.findFragmentById(R.id.settings_container) as? SettingsFragment)?.turnOnStartOnBoot()
            })
    }

    // Once after an update. The notes load in the background, so a slow or missing network never holds up the
    // start: it only costs one of the attempts, and the next start of this screen tries again.
    private fun showWhatsNew() {
        val prefs = ShizukuSettings.getLocalPreferences()
        val version = BuildConfig.VERSION_CODE
        val attempts = WhatsNew.attempts(version, prefs.getInt(WhatsNew.KEY_ATTEMPTS_VERSION, WhatsNew.NEVER), prefs.getInt(WhatsNew.KEY_ATTEMPTS, 0))
        val updated = packageManager.getPackageInfo(packageName, 0).let { it.lastUpdateTime > it.firstInstallTime }
        val action = WhatsNew.action(prefs.getInt(WhatsNew.KEY_SEEN, WhatsNew.NEVER), version, updated,
            ShizukuSettings.getWhatsNew(), UpdateHelper.isCheckForUpdatesEnabled(), attempts, UpdateHelper.hasReadNotes())
        if (action == WhatsNew.Action.MARK_SEEN) prefs.edit().putInt(WhatsNew.KEY_SEEN, version).apply()
        if (action != WhatsNew.Action.FETCH) return
        prefs.edit().putInt(WhatsNew.KEY_ATTEMPTS_VERSION, version).putInt(WhatsNew.KEY_ATTEMPTS, attempts + 1).apply()
        lifecycleScope.launch {
            val seen = prefs.getInt(WhatsNew.KEY_SEEN, WhatsNew.NEVER)
            val notes = UpdateHelper.fetchReleaseNotes(since = if (seen == WhatsNew.NEVER) null else UpdateHelper.Version.ofCode(seen))
                ?.takeIf { it.isNotEmpty() } ?: return@launch
            if (isFinishing) return@launch
            // The lock of Tsuyu may cover this screen. Then they wait until the user has passed it.
            lifecycle.withStarted {
                // A fast answer may come before the tabs have their height.
                binding.bottomNav.doOnLayout { showNotes(notes, version) }
            }
        }
    }

    private fun showNotes(notes: String, version: Int) {
        val dialog = notesDialog(WhatsNew.displayVersion(BuildConfig.VERSION_NAME), notes)
            .setPositiveButton(R.string.about_dialog_button_close, null)
            // Seen once closed, not once shown: Android may open the app again right after an update.
            .setOnDismissListener { ShizukuSettings.getLocalPreferences().edit().putInt(WhatsNew.KEY_SEEN, version).apply() }
            .show()
        // It turns up on its own, where the user may be about to tap something. That tap must not close it.
        val buttons = listOf(AlertDialog.BUTTON_POSITIVE, AlertDialog.BUTTON_NEUTRAL).map(dialog::getButton)
        fun setLocked(locked: Boolean) {
            dialog.setCancelable(!locked)
            buttons.forEach { it.isClickable = !locked }
        }
        setLocked(true)
        buttons[0].postDelayed({ setLocked(false) }, 1_000)
    }

    private fun notesDialog(version: String, notes: String): MaterialAlertDialogBuilder {
        // Ends above the tabs. Their padding is the space for the navigation bar of Android, where no dialog reaches.
        val tabs = binding.bottomNav.run { height - paddingBottom }
        return AppAlertDialogBuilder(this, wide = true)
            .setBackgroundInsetBottom(tabs + resources.getDimensionPixelSize(R.dimen.margin_vertical))
            .setTitle(getString(R.string.whats_new_title, version))
            .setMessage(WhatsNew.toHtml(notes).toHtml())
            .setNeutralButton(R.string.whats_new_full_notes) { _, _ ->
                CustomTabsHelper.launchUrlOrCopy(this, "https://github.com/HyperCriSiS/Tsuyu/releases/tag/v$version-tsuyu")
            }
    }

    private var updateOffer: Job? = null

    // Every update that the user starts shows first what it brings.
    private fun offerUpdate() {
        if (updateOffer?.isActive == true) return
        updateOffer = lifecycleScope.launch {
            val release = UpdateHelper.findUpdate() ?: return@launch
            if (release.notes.isBlank()) {
                UpdateHelper.installFound()
                return@launch
            }
            // The lock of Tsuyu may cover this screen.
            lifecycle.withStarted {
                notesDialog(release.version.toString(), release.notes)
                    .setNegativeButton(android.R.string.cancel, null)
                    .setPositiveButton(R.string.snackbar_action_update) { _, _ ->
                        UpdateHelper.setReadNotes(release.version)
                        UpdateHelper.installFound()
                    }
                    .show()
            }
        }
    }

    private val appsModel: AppsViewModel by viewModels()
    // One list per tab, kept while hidden: a switch only shows another list and binds nothing that did not change.
    private val adapters by unsafeLazy {
        listOf(R.id.tab_status, R.id.tab_log, R.id.tab_tools).associateWith { tab ->
            HomeAdapter(homeModel, appsModel, lifecycleScope, tab)
        }
    }

    private fun list(tab: Int): RecyclerView = when (tab) {
        R.id.tab_log -> binding.logList
        R.id.tab_tools -> binding.toolsList
        else -> binding.list
    }

    // A hidden list binds only once it is shown again.
    private fun updateTabs() = adapters.values.forEach { it.updateData() }

    // Settings and log entries may change while a tab is hidden. Rebinding the shown tab is left to the
    // observers, so a write during its own bind or click does not rebuild it.
    private val prefsListener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ ->
        adapters.filterKeys { it != binding.bottomNav.selectedItemId }.values.forEach { it.updateData() }
    }
    private lateinit var binding: HomeActivityBinding

    private val stateListener: (ShizukuStateMachine.State) -> Unit = {
        if (ShizukuStateMachine.isRunning()) {
            // Out of sight there is nothing to show, and onResume loads both.
            if (lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
                checkServerStatus()
                appsModel.load()
            }
            runOnUiThread {
                offerRestore()
                offerStartOnBoot()
            }
        } else if (ShizukuStateMachine.isDead() || it == ShizukuStateMachine.State.STOPPING) {
            // A service that hangs may stay on its way out. The card then offers to start again.
            checkServerStatus()
        } else if (it == ShizukuStateMachine.State.STARTING) {
            runOnUiThread { updateTabs() }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        binding = HomeActivityBinding.inflate(layoutInflater, rootView, true)

        homeModel.serviceStatus.observe(this) {
            if (it.status == Status.SUCCESS) {
                updateTabs()
            }
        }

        homeModel.shouldShowRebootDialog.observe(this) { shouldShow ->
            if (shouldShow) showExitDialog(
                getString(R.string.home_dialog_reboot_required_title),
                getString(R.string.home_dialog_reboot_required_message)
            )
        }

        homeModel.shouldShowUninstallDialog.observe(this) { shouldShow ->
            if (shouldShow) showExitDialog(
                getString(R.string.home_dialog_duplicate_app_detected_title),
                getString(R.string.home_dialog_duplicate_app_detected_message)
            )
        }

        homeModel.shouldShowBatteryOptimizationSnackbar.observe(this) { shouldShow ->
            if (shouldShow) SnackbarHelper.show(
                this,
                binding.root,
                msg = getString(R.string.snackbar_battery_optimization_home),
                duration = Snackbar.LENGTH_INDEFINITE,
                actionText = getString(R.string.snackbar_action_fix),
                action = { tryToOpen { SettingsHelper.requestIgnoreBatteryOptimizations(this, null) } }
            )
        }
        homeModel.checkBatteryOptimization()

        if (savedInstanceState == null) {
            val boot = ShizukuSettings.getStartOnBoot(this)
            // Without notifications these have nothing to say, or cannot say that something failed.
            val notifies = boot || ShizukuSettings.getWatchdog() || ShizukuSettings.getRemindAfterBoot() ||
                UpdateCheckWorker.isEnabled() || UsageInsight.isIndicatorEnabled()
            // Who said no to notifications is only asked again when turning on something that needs them.
            askForPermissions(localNetwork = boot, notifications = notifies && !shouldShowRequestPermissionRationale(NOTIFICATIONS),
                tapped = false)
        }

        // Comes after every load, also after one of the packages.
        appsModel.grantedCount.observe(this) {
            if (it.status == Status.SUCCESS) {
                updateTabs()
            }
        }

        // The status says when a start waits for Wi-Fi, and has to forget it when that is canceled.
        AdbStartWorker.changes(this).observe(this) { updateTabs() }

        UpdateHelper.signingKeyRequest = signingKeyRequest

        // Only on a fresh launch from the notification, not when the activity is recreated or reopened from Recents.
        val fresh = savedInstanceState == null && intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY == 0
        if (!fresh || !UpdateHelper.isRequest(intent)) lifecycleScope.launch {
            if (UpdateHelper.isCheckForUpdatesEnabled() && UpdateHelper.isNewUpdateAvailable()) {
                SnackbarHelper.show(
                    this@HomeActivity,
                    binding.root,
                    msg = getString(R.string.snackbar_update_available),
                    duration = Snackbar.LENGTH_INDEFINITE,
                    actionText = getString(R.string.snackbar_action_update),
                    action = { offerUpdate() }
                )
                UpdateHelper.updateLastPromptedVersion()
            }
        }

        val cardSpacing = resources.getDimension(R.dimen.card_spacing)
        val marginHorizontal = resources.getDimension(R.dimen.margin_horizontal)
        val marginVertical = resources.getDimension(R.dimen.margin_vertical)

        val itemSpacing = cardSpacing / 2f
        val edgeSpacingH = marginHorizontal
        val edgeSpacingV = marginVertical - itemSpacing

        for ((tab, adapter) in adapters) {
            val recyclerView = list(tab)
            recyclerView.adapter = adapter
            recyclerView.fixEdgeEffect()
            recyclerView.addItemSpacing(top = itemSpacing, bottom = itemSpacing)
            recyclerView.addEdgeSpacing(top = edgeSpacingV, bottom = edgeSpacingV, left = edgeSpacingH, right = edgeSpacingH)
        }
        ShizukuSettings.getPreferences().registerOnSharedPreferenceChangeListener(prefsListener)

        binding.bottomNav.setOnItemSelectedListener { item ->
            showTab(item.itemId)
            true
        }
        val tab = savedInstanceState?.getInt(KEY_TAB) ?: R.id.tab_status
        if (tab == binding.bottomNav.selectedItemId) showTab(tab) else binding.bottomNav.selectedItemId = tab

        ShizukuStateMachine.addListener(stateListener)

        if (fresh) handleIntent(intent)
        if (savedInstanceState == null) showWhatsNew()
    }

    private fun showTab(id: Int) {
        for (tab in adapters.keys) list(tab).isVisible = tab == id
        binding.settingsContainer.isVisible = id == R.id.tab_settings
        // Each list keeps its own scroll position, so the app bar follows the one shown.
        if (id != R.id.tab_settings) findViewById<AppBarLayout>(R.id.toolbar_container).setLifted(list(id).canScrollVertically(-1))

        if (id == R.id.tab_settings && supportFragmentManager.findFragmentById(R.id.settings_container) == null) {
            supportFragmentManager.beginTransaction().add(R.id.settings_container, SettingsFragment()).commit()
        }

        if (id == R.id.tab_status) supportActionBar?.setLogo(R.drawable.ic_toolbar_logo) else supportActionBar?.setLogo(null)
        title = if (id == R.id.tab_status) getString(R.string.app_name) else binding.bottomNav.menu.findItem(id).title
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt(KEY_TAB, binding.bottomNav.selectedItemId)
    }

    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        intent?.let { handleIntent(it) }
    }

    // What a notification or the pairing flow asks for, whether it starts this screen or finds it open.
    private fun handleIntent(intent: Intent) {
        intent.let {
            if (UpdateHelper.isRequest(it, EXTRA_SHOW_PAIRING_DIALOG)) showAccessibilityDialog()

            if (UpdateHelper.isRequest(it)) offerUpdate()

            if (UpdateHelper.isRequest(it, EXTRA_START_SERVICE_VIA_WADB)) {
                val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                nm.cancel(AdbPairingService.NOTIFICATION_ID)
                StartActions.startWireless(this, lifecycleScope)
            }
        }
    }

    // Apps that come or go while the list is on screen. One install or update sends several broadcasts.
    private val packageReceiver = object : BroadcastReceiver() {
        private var reload: Job? = null
        override fun onReceive(context: Context, intent: Intent) {
            reload?.cancel()
            reload = lifecycleScope.launch {
                delay(500)
                appsModel.load()
            }
        }
    }

    override fun onStart() {
        super.onStart()
        val filter = IntentFilter(Intent.ACTION_PACKAGE_ADDED).apply {
            addAction(Intent.ACTION_PACKAGE_REMOVED)
            addDataScheme("package")
        }
        // Only the system sends these, so no flag. ContextCompat would need a permission before Android 13.
        registerReceiver(packageReceiver, filter)
    }

    override fun onStop() {
        super.onStop()
        unregisterReceiver(packageReceiver)
    }

    override fun onResume() {
        super.onResume()
        checkServerStatus()
        appsModel.load()
        if (UpdateHelper.takePendingUpdate()) {
            lifecycleScope.launch { UpdateHelper.update() }
        }
    }

    override fun onPause() {
        super.onPause()
        // Not when the lock covers this screen: nobody has seen the hint yet, and it does not come again.
        if (findViewById<View>(android.R.id.content).isVisible) SnackbarHelper.dismiss()
    }

    private fun showExitDialog(title: String, message: String) {
        val dialog = AppAlertDialogBuilder(this)
            .setTitle(title)
            .setMessage(message)
            .setPositiveButton(R.string.home_dialog_button_exit, null)
            .setOnDismissListener {
                this.finishAffinity()
            }
            .create()

        dialog.setCanceledOnTouchOutside(false)
        dialog.show()
    }

    private fun checkServerStatus() {
        homeModel.reload()
    }

    private val signingKeyRequest: () -> Unit = { askForSigningKey() }

    override fun onDestroy() {
        ShizukuStateMachine.removeListener(stateListener)
        ShizukuSettings.getPreferences().unregisterOnSharedPreferenceChangeListener(prefsListener)
        // A newer instance may already have taken the slot.
        if (UpdateHelper.signingKeyRequest === signingKeyRequest) UpdateHelper.signingKeyRequest = null
        super.onDestroy()
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menuInflater.inflate(R.menu.main, menu)
        return true
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        return when (item.itemId) {
            R.id.action_changelog -> {
                CustomTabsHelper.launchUrlOrCopy(this, "https://github.com/HyperCriSiS/Tsuyu/releases/tag/v${BuildConfig.VERSION_NAME}")
                true
            }
            R.id.action_about -> {
                val binding = AboutDialogBinding.inflate(LayoutInflater.from(this), null, false)
                binding.sourceCode.movementMethod = LinkMovementMethod.getInstance()
                binding.sourceCode.text = getString(
                    R.string.about_view_source_code,
                    "<b><a href=\"https://github.com/HyperCriSiS/Tsuyu\">GitHub</a></b>"
                ).toHtml()
                binding.icon.setImageBitmap(
                    AppIconCache.getOrLoadBitmap(
                        this,
                        applicationInfo,
                        Process.myUid() / 100000,
                        resources.getDimensionPixelOffset(R.dimen.default_app_icon_size)
                    )
                )
                binding.versionName.text = packageManager.getPackageInfo(packageName, 0).versionName

                binding.btnUpdate.setOnClickListener { offerUpdate() }

                val dialog = AppAlertDialogBuilder(this)
                    .setView(binding.root)
                    .create()

                binding.btnClose.setOnClickListener {
                    dialog.dismiss()
                }
                
                dialog.show()
                true
            }
            else -> super.onOptionsItemSelected(item)
        }
    }

    companion object {
        // Both carry UpdateHelper.requestSecret.
        const val EXTRA_SHOW_PAIRING_DIALOG = "show_pairing_dialog"
        const val EXTRA_START_SERVICE_VIA_WADB = "start_service_via_wadb"
        private const val KEY_TAB = "tab"
        private const val NOTIFICATIONS = "android.permission.POST_NOTIFICATIONS"
    }

}
