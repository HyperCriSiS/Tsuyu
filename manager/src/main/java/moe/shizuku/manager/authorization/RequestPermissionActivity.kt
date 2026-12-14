package moe.shizuku.manager.authorization

import moe.shizuku.manager.utils.ActivityLog
import android.app.Dialog
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.hardware.biometrics.BiometricManager
import android.hardware.biometrics.BiometricPrompt
import android.os.Build
import android.os.Bundle
import android.os.CancellationSignal
import android.text.TextUtils
import androidx.core.text.BidiFormatter
import android.text.method.LinkMovementMethod
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.TimeoutCancellationException
import moe.shizuku.manager.Helps
import moe.shizuku.manager.R
import moe.shizuku.manager.ShizukuSettings
import moe.shizuku.manager.app.AppActivity
import moe.shizuku.manager.databinding.ConfirmationDialogBinding
import moe.shizuku.manager.ktx.toHtml
import moe.shizuku.manager.utils.Logger.LOGGER
import moe.shizuku.manager.utils.ShizukuStateMachine
import rikka.core.res.resolveColor
import rikka.html.text.HtmlCompat
import rikka.shizuku.Shizuku
import rikka.shizuku.ShizukuApiConstants.REQUEST_PERMISSION_REPLY_ALLOWED
import rikka.shizuku.ShizukuApiConstants.REQUEST_PERMISSION_REPLY_IS_ONETIME
import rikka.shizuku.server.ServerConstants.REQUEST_PERMISSION_REPLY_EXPIRES_IN_MS

private const val ONE_HOUR_MS = 60 * 60 * 1000L
private const val MAX_LABEL_LENGTH = 64
private const val BIDI_CONTROLS = "\u061C\u200E\u200F\u202A\u202B\u202C\u202D\u202E\u2066\u2067\u2068\u2069"
private val WHITESPACE = Regex("[\\s\\p{Z}]+")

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

class RequestPermissionActivity : AppActivity() {

    private lateinit var dialog: Dialog

    private fun setResult(requestUid: Int, requestPid: Int, requestCode: Int, allowed: Boolean, onetime: Boolean, expiresIn: Long = 0) {
        val data = Bundle()
        data.putBoolean(REQUEST_PERMISSION_REPLY_ALLOWED, allowed)
        data.putBoolean(REQUEST_PERMISSION_REPLY_IS_ONETIME, onetime)
        if (expiresIn > 0) data.putLong(REQUEST_PERMISSION_REPLY_EXPIRES_IN_MS, expiresIn)
        try {
            Shizuku.dispatchPermissionConfirmationResult(requestUid, requestPid, requestCode, data)
        } catch (e: Throwable) {
            LOGGER.e("dispatchPermissionConfirmationResult")
        }
    }

    private fun checkSelfPermission(): Boolean {
        val permission = Shizuku.checkRemotePermission("android.permission.GRANT_RUNTIME_PERMISSIONS") == PackageManager.PERMISSION_GRANTED
        if (permission) return true

        val icon = getDrawable(R.drawable.ic_system_icon)
        icon?.setTint(theme.resolveColor(android.R.attr.colorAccent))

        val dialog = MaterialAlertDialogBuilder(this)
                .setIcon(icon)
                .setTitle("${getString(R.string.service_name)}: ${getString(R.string.app_management_dialog_adb_is_limited_title)}")
                .setMessage(getString(R.string.app_management_dialog_adb_is_limited_message, Helps.ADB.get()).toHtml(HtmlCompat.FROM_HTML_OPTION_TRIM_WHITESPACE))
                .setPositiveButton(android.R.string.ok, null)
                .setOnDismissListener { finish() }
                .create()
        dialog.setOnShowListener {
            (it as AlertDialog).findViewById<TextView>(android.R.id.message)?.movementMethod = LinkMovementMethod.getInstance()
        }
        try {
            dialog.show()
        } catch (ignored: Throwable) {
        }
        return false
    }

    private fun waitForBinder(): Boolean {
        return runBlocking {
            try { 
                withTimeout(5000) {
                    ShizukuStateMachine.asFlow().first { it == ShizukuStateMachine.State.RUNNING }
                }
                true
            } catch (e: TimeoutCancellationException) {
                LOGGER.e(e, "Binder not received in 5s")
                false
            }
        }
    }

    /** Runs [onConfirmed] once the user has passed the screen lock, or at once if that is off or not set up. */
    private fun confirmWithScreenLock(label: String, onConfirmed: () -> Unit) {
        val authenticators = BiometricManager.Authenticators.BIOMETRIC_STRONG or BiometricManager.Authenticators.DEVICE_CREDENTIAL
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R || !ShizukuSettings.getConfirmGrants() ||
            getSystemService(BiometricManager::class.java).canAuthenticate(authenticators) != BiometricManager.BIOMETRIC_SUCCESS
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
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) = onConfirmed()
            })
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        if (!waitForBinder()) {
            finish()
            return
        }

        val uid = intent.getIntExtra("uid", -1)
        val pid = intent.getIntExtra("pid", -1)
        val requestCode = intent.getIntExtra("requestCode", -1)
        val ai = intent.getParcelableExtra<ApplicationInfo>("applicationInfo")
        if (uid == -1 || pid == -1 || ai == null) {
            finish()
            return
        }
        if (!checkSelfPermission()) {
            setResult(uid, pid, requestCode, allowed = false, onetime = true)
            return
        }

        val label = try {
            sanitizeLabel(ai.loadLabel(packageManager))
        } catch (e: Exception) {
            ""
        }.ifEmpty { ai.packageName }

        val binding = ConfirmationDialogBinding.inflate(layoutInflater).apply {
            button1.setOnClickListener {
                confirmWithScreenLock(label) {
                    setResult(uid, pid, requestCode, allowed = true, onetime = false)
                    ActivityLog.add(ActivityLog.Event.REQUEST_ALLOWED, label)
                    dialog.dismiss()
                }
            }
            // The log names the kind of a limited grant with the text of its button.
            buttonOneHour.setOnClickListener {
                confirmWithScreenLock(label) {
                    setResult(uid, pid, requestCode, allowed = true, onetime = true, expiresIn = ONE_HOUR_MS)
                    ActivityLog.add(ActivityLog.Event.REQUEST_ALLOWED, "$label (${buttonOneHour.text})")
                    dialog.dismiss()
                }
            }
            buttonOneTime.setOnClickListener {
                confirmWithScreenLock(label) {
                    setResult(uid, pid, requestCode, allowed = true, onetime = true)
                    ActivityLog.add(ActivityLog.Event.REQUEST_ALLOWED, "$label (${buttonOneTime.text})")
                    dialog.dismiss()
                }
            }
            button3.setOnClickListener {
                setResult(uid, pid, requestCode, allowed = false, onetime = true)
                ActivityLog.add(ActivityLog.Event.REQUEST_DENIED, label)
                dialog.dismiss()
            }
            // Not one-time: the server stores the denial and answers later requests without a dialog.
            buttonDenyAlways.setOnClickListener {
                setResult(uid, pid, requestCode, allowed = false, onetime = false)
                ActivityLog.add(ActivityLog.Event.REQUEST_DENIED, "$label (${buttonDenyAlways.text})")
                dialog.dismiss()
            }
            title.text = HtmlCompat.fromHtml(getString(R.string.permission_warning_template,
                    TextUtils.htmlEncode(BidiFormatter.getInstance().unicodeWrap(label)), getString(R.string.permission_group_description)))
        }

        dialog = MaterialAlertDialogBuilder(this)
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
