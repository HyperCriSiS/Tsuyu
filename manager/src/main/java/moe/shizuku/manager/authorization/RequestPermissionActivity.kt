package moe.shizuku.manager.authorization

import moe.shizuku.manager.utils.ActivityLog
import android.app.Activity
import android.app.Dialog
import android.content.Context
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ContextWrapper
import android.content.pm.ApplicationInfo
import android.content.pm.InstallSourceInfo
import android.content.pm.PackageManager
import android.hardware.biometrics.BiometricManager
import android.hardware.biometrics.BiometricPrompt
import android.icu.text.MeasureFormat
import android.icu.util.Measure
import android.icu.util.MeasureUnit
import android.os.Build
import android.os.Bundle
import android.os.CancellationSignal
import android.os.IBinder
import android.os.SystemClock
import android.text.InputType
import android.text.TextUtils
import android.text.format.DateUtils
import androidx.core.text.BidiFormatter
import android.text.method.LinkMovementMethod
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.core.content.ContextCompat
import androidx.core.view.isVisible
import androidx.core.view.updatePadding
import com.google.android.material.color.MaterialColors
import moe.shizuku.manager.app.AppAlertDialogBuilder
import android.widget.Toast
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import moe.shizuku.manager.Helps
import moe.shizuku.manager.R
import moe.shizuku.manager.ShizukuSettings
import moe.shizuku.manager.app.AppActivity
import moe.shizuku.manager.databinding.ConfirmationDialogBinding
import moe.shizuku.manager.ktx.toHtml
import moe.shizuku.manager.utils.Backup
import moe.shizuku.manager.utils.Logger.LOGGER
import moe.shizuku.manager.utils.ShizukuSystemApis
import moe.shizuku.manager.utils.UsageInsight
import moe.shizuku.manager.utils.ShizukuStateMachine
import rikka.html.text.HtmlCompat
import rikka.shizuku.Shizuku
import rikka.shizuku.ShizukuBinderWrapper
import rikka.shizuku.SystemServiceHelper
import rikka.shizuku.ShizukuApiConstants.REQUEST_PERMISSION_REPLY_ALLOWED
import rikka.shizuku.ShizukuApiConstants.REQUEST_PERMISSION_REPLY_IS_ONETIME
import rikka.shizuku.server.ServerConstants.REQUEST_PERMISSION_REPLY_CONFIG_ONLY
import rikka.shizuku.server.ServerConstants.REQUEST_PERMISSION_REPLY_EXPIRES_IN_MS

private const val MINUTE_MS = 60 * 1000L
private const val ONE_HOUR_MS = 60 * MINUTE_MS
private const val MAX_CUSTOM_MINUTES = 24 * 60

/** The minutes typed for a custom grant, null if they are no number from 1 minute to 24 hours. */
internal fun customGrantMinutes(text: String): Int? = text.trim().toIntOrNull()?.takeIf { it in 1..MAX_CUSTOM_MINUTES }
private const val MAX_LABEL_LENGTH = 64
private const val BIDI_CONTROLS = "\u061C\u200E\u200F\u202A\u202B\u202C\u202D\u202E\u2066\u2067\u2068\u2069"
private val WHITESPACE = Regex("[\\s\\p{Z}]+")

// Installers that say nothing about where the file came from.
private val NO_SOURCE = setOf("com.android.shell", "com.android.packageinstaller", "com.google.android.packageinstaller")

/**
 * The store or app that installed [packageName], null for a file or adb, a failure if Android gave no
 * answer. Asked through the server, since the manager cannot see other apps. A file opened in the system
 * installer counts the app that opened it.
 */
private fun installerOf(packageName: String, userId: Int): Result<String?> = runCatching {
    val pm = Class.forName("android.content.pm.IPackageManager\$Stub").getMethod("asInterface", IBinder::class.java)
        .invoke(null, ShizukuBinderWrapper(SystemServiceHelper.getSystemService("package")))!!
    val names = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        // Android 14 added the user to the call.
        val method = pm.javaClass.methods.first { it.name == "getInstallSourceInfo" }
        val info = (if (method.parameterCount == 2) method.invoke(pm, packageName, userId) else method.invoke(pm, packageName)) as InstallSourceInfo
        listOf(info.installingPackageName, info.initiatingPackageName)
    } else {
        listOf(pm.javaClass.getMethod("getInstallerPackageName", String::class.java).invoke(pm, packageName) as String?)
    }
    names.firstOrNull { it != null && it !in NO_SOURCE }
}

/** Makes an app label safe to show: it comes from the requesting app and may try to spoof the dialog. */
internal fun sanitizeLabel(label: CharSequence): String {
    val clean = label
        .filterNot { it in BIDI_CONTROLS || (it.isISOControl() && !it.isWhitespace()) }
        .replace(WHITESPACE, " ")
        .trim()
    if (clean.length <= MAX_LABEL_LENGTH) return clean
    val cut = if (clean[MAX_LABEL_LENGTH - 1].isHighSurrogate()) MAX_LABEL_LENGTH - 1 else MAX_LABEL_LENGTH
    return clean.take(cut).trimEnd() + "\u2026"
}

/**
 * Whether the answer of canAuthenticate means that there is no screen lock to confirm with. Anything else,
 * also an error that passes, still goes to the prompt, which then fails without granting.
 */
internal fun noScreenLock(status: Int) =
    status == BiometricManager.BIOMETRIC_ERROR_NONE_ENROLLED || status == BiometricManager.BIOMETRIC_ERROR_NO_HARDWARE

/**
 * A passed screen lock covers further grants in the app lists for a short time, so that several apps do
 * not ask one by one. Kept in memory only, and dropped when the activity leaves the screen.
 */
internal object GrantGrace {
    private const val GRACE_MS = 30 * 1000L
    private var confirmedAt: Long? = null

    fun confirmed(now: Long) {
        confirmedAt = now
    }

    fun active(now: Long) = confirmedAt?.let { now - it in 0 until GRACE_MS } == true

    fun reset() {
        confirmedAt = null
    }
}

/**
 * Runs [onConfirmed] once the user has passed the screen lock, or at once if that is off or there is none.
 * [grace] is for grants in the app lists only: a request that an app raises always asks.
 */
internal fun Activity.confirmWithScreenLock(label: String, grace: Boolean = false, onConfirmed: () -> Unit) {
    val authenticators = BiometricManager.Authenticators.BIOMETRIC_STRONG or BiometricManager.Authenticators.DEVICE_CREDENTIAL
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R || !ShizukuSettings.getConfirmGrants() ||
        noScreenLock(getSystemService(BiometricManager::class.java).canAuthenticate(authenticators)) ||
        (grace && GrantGrace.active(SystemClock.elapsedRealtime()))
    ) {
        onConfirmed()
        return
    }
    BiometricPrompt.Builder(this)
        .setTitle(getString(R.string.settings_confirm_grants))
        .setSubtitle(label)
        .setAllowedAuthenticators(authenticators)
        .build()
        .authenticate(CancellationSignal(), mainExecutor, object : BiometricPrompt.AuthenticationCallback() {
            override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                if (grace) GrantGrace.confirmed(SystemClock.elapsedRealtime())
                onConfirmed()
            }

            // The dialog stays, so say why nothing happened. Android brings the text.
            override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                if (errorCode != BiometricPrompt.BIOMETRIC_ERROR_USER_CANCELED) {
                    Toast.makeText(this@confirmWithScreenLock, errString, Toast.LENGTH_LONG).show()
                }
            }
        })
}

/**
 * The same for a grant made in a list, whose views know only a context. Without an activity nothing is
 * granted. Taking access away never asks.
 */
internal fun Context.confirmGrant(label: String, onConfirmed: () -> Unit) {
    when (this) {
        is Activity -> confirmWithScreenLock(label, grace = true, onConfirmed)
        is ContextWrapper -> baseContext.confirmGrant(label, onConfirmed)
    }
}

class RequestPermissionActivity : AppActivity() {

    private lateinit var dialog: Dialog

    // Set while the "adb permissions are limited" dialog waits: the request must not stay unanswered.
    private var pendingDeny: (() -> Unit)? = null

    /** @return false if the answer did not reach the server */
    private fun setResult(requestUid: Int, requestPid: Int, requestCode: Int, allowed: Boolean, onetime: Boolean, expiresIn: Long = 0, configOnly: Boolean = false): Boolean {
        pendingDeny = null
        val data = Bundle()
        data.putBoolean(REQUEST_PERMISSION_REPLY_ALLOWED, allowed)
        data.putBoolean(REQUEST_PERMISSION_REPLY_IS_ONETIME, onetime)
        if (expiresIn > 0) data.putLong(REQUEST_PERMISSION_REPLY_EXPIRES_IN_MS, expiresIn)
        if (configOnly) data.putBoolean(REQUEST_PERMISSION_REPLY_CONFIG_ONLY, true)
        return try {
            Shizuku.dispatchPermissionConfirmationResult(requestUid, requestPid, requestCode, data)
            true
        } catch (e: Throwable) {
            LOGGER.e("dispatchPermissionConfirmationResult")
            false
        }
    }

    /**
     * Where adb may not grant runtime permissions, explains that and offers "Allow anyway".
     *
     * @return true where adb can grant the runtime permission; otherwise one of the callbacks runs later
     */
    private fun checkSelfPermission(onDeny: () -> Unit, onAllowAnyway: () -> Unit): Boolean {
        val permission = Shizuku.checkRemotePermission("android.permission.GRANT_RUNTIME_PERMISSIONS") == PackageManager.PERMISSION_GRANTED
        if (permission) return true

        var allowAnyway = false
        val dialog = AppAlertDialogBuilder(this)
                .setIcon(R.drawable.ic_logo)
                .setTitle("${getString(R.string.service_name)}: ${getString(R.string.app_management_dialog_adb_is_limited_title)}")
                .setMessage((getString(R.string.app_management_dialog_adb_is_limited_message, Helps.ADB.get()) +
                    "<p>" + TextUtils.htmlEncode(getString(R.string.adb_limited_allow_anyway_note)))
                    .toHtml(HtmlCompat.FROM_HTML_OPTION_TRIM_WHITESPACE))
                .setPositiveButton(android.R.string.ok, null)
                .setNeutralButton(R.string.adb_limited_allow_anyway) { _, _ -> allowAnyway = true }
                .setOnDismissListener {
                    if (allowAnyway) {
                        pendingDeny = null
                        onAllowAnyway()
                    } else {
                        onDeny()
                    }
                }
                .create()
        dialog.setOnShowListener {
            (it as AlertDialog).findViewById<TextView>(android.R.id.message)?.movementMethod = LinkMovementMethod.getInstance()
        }
        try {
            dialog.show()
        } catch (ignored: Throwable) {
            onDeny()
        }
        return false
    }

    /** Asks for the minutes of a custom grant. Nothing happens if the dialog is canceled or the input is no valid time. */
    private fun askMinutes(onChosen: (Int) -> Unit) {
        val pad = (24 * resources.displayMetrics.density).toInt()
        val input = EditText(this).apply { inputType = InputType.TYPE_CLASS_NUMBER }
        val minutes = AppAlertDialogBuilder(this)
            .setTitle(R.string.grant_dialog_custom_title)
            .setView(FrameLayout(this).apply { setPadding(pad, pad / 2, pad, 0); addView(input) })
            .setPositiveButton(android.R.string.ok) { _, _ -> customGrantMinutes(input.text.toString())?.let(onChosen) }
            .setNegativeButton(android.R.string.cancel, null)
            .create()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            minutes.window?.setHideOverlayWindows(true)
        }
        minutes.show()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // Not blocking: the binder this waits for is delivered on the main thread.
        lifecycleScope.launch {
            if (withTimeoutOrNull(5000) { ShizukuStateMachine.asFlow().first { it == ShizukuStateMachine.State.RUNNING } } == null) {
                LOGGER.e("Binder not received in 5s")
                finish()
            } else {
                onBinderReceived()
            }
        }
    }

    private fun onBinderReceived() {
        val uid = intent.getIntExtra("uid", -1)
        val pid = intent.getIntExtra("pid", -1)
        val requestCode = intent.getIntExtra("requestCode", -1)
        val ai = intent.getParcelableExtra<ApplicationInfo>("applicationInfo")
        // An app that may call system services can start this dialog as shell, with any name and UID in it.
        if (uid == -1 || pid == -1 || ai == null || !UsageInsight.isFromServer(intent.extras)) {
            finish()
            return
        }
        val label = try {
            sanitizeLabel(ai.loadLabel(packageManager))
        } catch (e: Exception) {
            ""
        }.ifEmpty { ai.packageName }

        // "Block new requests": the server answers itself. Right after its start it may not know the setting yet.
        if (ShizukuSettings.getBlockRequests()) {
            if (setResult(uid, pid, requestCode, allowed = false, onetime = true)) ActivityLog.add(ActivityLog.Event.REQUEST_BLOCKED, label)
            finish()
            return
        }

        pendingDeny = { setResult(uid, pid, requestCode, allowed = false, onetime = true) }
        val canGrant = checkSelfPermission(
            onDeny = {
                pendingDeny?.invoke()
                finish()
            },
            onAllowAnyway = { showRequest(uid, pid, requestCode, label, ai.packageName, configOnly = true) }
        )
        if (canGrant) {
            pendingDeny = null
            showRequest(uid, pid, requestCode, label, ai.packageName, configOnly = false)
        }
    }

    override fun onDestroy() {
        if (isFinishing) pendingDeny?.invoke()
        super.onDestroy()
    }

    /** Where the app came from, how new it is and who signed it, so that an impostor stands out. */
    private fun ConfirmationDialogBinding.showDetails(packageName: String, userId: Int) {
        val pi = Backup.packageInfo(packageName, userId) ?: return
        details.isVisible = true
        title.updatePadding(bottom = (8 * resources.displayMetrics.density).toInt())

        val source = installerOf(packageName, userId).fold({ installer ->
            installer?.let {
                ShizukuSystemApis.getPackageInfo(it, 0, userId)?.applicationInfo?.let { ai -> sanitizeLabel(ai.loadLabel(packageManager)) }?.ifEmpty { null } ?: it
            } ?: getString(R.string.request_detail_source_unknown)
        }, { getString(R.string.request_detail_source_unavailable) })
        detailSource.text = getString(R.string.request_detail_source, source)

        val now = System.currentTimeMillis()
        detailInstalled.text = getString(R.string.request_detail_installed,
            DateUtils.getRelativeTimeSpanString(pi.firstInstallTime, now, DateUtils.MINUTE_IN_MILLIS))
        if (now - pi.firstInstallTime < DateUtils.DAY_IN_MILLIS) {
            val size = (18 * resources.displayMetrics.density).toInt()
            val warning = ContextCompat.getDrawable(this@RequestPermissionActivity, R.drawable.ic_warning_24)!!.mutate().apply {
                setTint(MaterialColors.getColor(detailInstalled, R.attr.goldColor))
                setBounds(0, 0, size, size)
            }
            detailInstalled.setCompoundDrawablesRelative(warning, null, null, null)
            detailInstalled.setTextColor(MaterialColors.getColor(detailInstalled, android.R.attr.textColorPrimary))
        }

        val fingerprint = Backup.signers(pi).firstOrNull()?.uppercase()?.chunked(2)?.joinToString(":")
        if (fingerprint == null) {
            detailSignature.isVisible = false
            return
        }
        detailSignature.text = getString(R.string.request_detail_signature, fingerprint.take(11) + "\u2026")
        detailSignature.setOnClickListener {
            getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("SHA-256", fingerprint))
            Toast.makeText(this@RequestPermissionActivity, R.string.toast_copied_to_clipboard, Toast.LENGTH_SHORT).show()
        }
        detailSignature.setOnLongClickListener { it.performClick() }
    }

    /** [configOnly]: "Allow all the time" is stored without the runtime permission. The limited grants never use it. */
    private fun showRequest(uid: Int, pid: Int, requestCode: Int, label: String, packageName: String, configOnly: Boolean) {
        // The log gets the answer only if it reached the server: a dead service has granted nothing.
        fun answer(event: ActivityLog.Event, detail: String, allowed: Boolean, onetime: Boolean, expiresIn: Long = 0, configOnly: Boolean = false) {
            if (setResult(uid, pid, requestCode, allowed, onetime, expiresIn, configOnly)) {
                ActivityLog.add(event, detail)
            } else {
                Toast.makeText(this, getString(R.string.home_status_service_not_running, getString(R.string.service_name)), Toast.LENGTH_LONG).show()
            }
            dialog.dismiss()
        }
        val binding = ConfirmationDialogBinding.inflate(layoutInflater).apply {
            button1.setOnClickListener {
                confirmWithScreenLock(label) {
                    answer(ActivityLog.Event.REQUEST_ALLOWED, label, allowed = true, onetime = false, configOnly = configOnly)
                }
            }
            // The log names the kind of a limited grant with the text of its button.
            buttonFiveMinutes.setOnClickListener {
                confirmWithScreenLock(label) {
                    answer(ActivityLog.Event.REQUEST_ALLOWED, "$label (${buttonFiveMinutes.text})", allowed = true, onetime = true, expiresIn = 5 * MINUTE_MS)
                }
            }
            buttonCustom.setOnClickListener {
                askMinutes { minutes ->
                    val time = MeasureFormat.getInstance(resources.configuration.locales[0], MeasureFormat.FormatWidth.SHORT)
                        .format(Measure(minutes, MeasureUnit.MINUTE))
                    confirmWithScreenLock(label) {
                        answer(ActivityLog.Event.REQUEST_ALLOWED, "$label ($time)", allowed = true, onetime = true, expiresIn = minutes * MINUTE_MS)
                    }
                }
            }
            buttonOneHour.setOnClickListener {
                confirmWithScreenLock(label) {
                    answer(ActivityLog.Event.REQUEST_ALLOWED, "$label (${buttonOneHour.text})", allowed = true, onetime = true, expiresIn = ONE_HOUR_MS)
                }
            }
            buttonOneTime.setOnClickListener {
                confirmWithScreenLock(label) {
                    answer(ActivityLog.Event.REQUEST_ALLOWED, "$label (${buttonOneTime.text})", allowed = true, onetime = true)
                }
            }
            button3.setOnClickListener {
                answer(ActivityLog.Event.REQUEST_DENIED, label, allowed = false, onetime = true)
            }
            // Not one-time: the server stores the denial and answers later requests without a dialog.
            buttonDenyAlways.setOnClickListener {
                answer(ActivityLog.Event.REQUEST_DENIED, "$label (${buttonDenyAlways.text})", allowed = false, onetime = false)
            }
            title.text = HtmlCompat.fromHtml(getString(R.string.permission_warning_template,
                    TextUtils.htmlEncode(BidiFormatter.getInstance().unicodeWrap(label)), getString(R.string.permission_group_description)))
            showDetails(packageName, uid / 100000)
        }

        dialog = AppAlertDialogBuilder(this)
                .setView(binding.root)
                .setCancelable(false)
                .setOnDismissListener { finish() }
                .create()
        dialog.setCanceledOnTouchOutside(false)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            dialog.window?.setHideOverlayWindows(true)
        }
        dialog.show()
    }
}
