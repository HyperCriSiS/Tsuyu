package moe.shizuku.manager.authorization

import moe.shizuku.manager.utils.ActivityLog
import android.app.Activity
import android.app.Dialog
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.hardware.biometrics.BiometricManager
import android.hardware.biometrics.BiometricPrompt
import android.icu.text.MeasureFormat
import android.icu.util.Measure
import android.icu.util.MeasureUnit
import android.os.Build
import android.os.Bundle
import android.os.CancellationSignal
import android.os.Process
import android.os.SystemClock
import android.text.InputType
import android.text.TextUtils
import androidx.core.view.isVisible
import androidx.annotation.RequiresApi
import androidx.core.text.BidiFormatter
import android.text.method.LinkMovementMethod
import android.view.View
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.core.view.updatePadding
import moe.shizuku.manager.app.AppAlertDialogBuilder
import android.widget.Toast
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import moe.shizuku.manager.Helps
import moe.shizuku.manager.R
import moe.shizuku.manager.utils.refuseCoveredTaps
import moe.shizuku.manager.ShizukuSettings
import moe.shizuku.manager.app.AppActivity
import moe.shizuku.manager.databinding.ConfirmationDialogBinding
import moe.shizuku.manager.ktx.toHtml
import moe.shizuku.manager.utils.Logger.LOGGER
import moe.shizuku.manager.utils.UsageInsight
import moe.shizuku.manager.utils.ShizukuStateMachine
import moe.shizuku.manager.utils.ShizukuSystemApis
import rikka.html.text.HtmlCompat
import rikka.shizuku.Shizuku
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

private const val TAP_GUARD_MS = 500L

/**
 * Tells whether a tap on an answer counts. Not right after the dialog appeared, and not while something else
 * has the focus: an app can raise the request under a tap that was meant for the app itself.
 */
internal class TapGuard {

    private var since: Long? = null
    private var hadFocus = false

    fun onFocus(focused: Boolean, now: Long) {
        if (focused) {
            hadFocus = true
            since = now
        } else if (hadFocus) since = null
    }

    /** HyperOS was seen to leave the focus with the empty window behind the dialog. Then the first frame counts. */
    fun onDraw(now: Long) {
        if (!hadFocus && since == null) since = now
    }

    fun counts(now: Long) = since?.let { now - it >= TAP_GUARD_MS } == true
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
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R || !ShizukuSettings.getConfirmGrants() || !hasScreenLock() ||
        (grace && GrantGrace.active(SystemClock.elapsedRealtime()))
    ) {
        onConfirmed()
        return
    }
    askForScreenLock(getString(R.string.settings_confirm_grants), label) {
        if (grace) GrantGrace.confirmed(SystemClock.elapsedRealtime())
        onConfirmed()
    }
}

internal const val SCREEN_LOCK = BiometricManager.Authenticators.BIOMETRIC_STRONG or BiometricManager.Authenticators.DEVICE_CREDENTIAL

@RequiresApi(Build.VERSION_CODES.R)
internal fun Context.hasScreenLock() = !noScreenLock(getSystemService(BiometricManager::class.java).canAuthenticate(SCREEN_LOCK))

/** Asks for biometrics or the screen lock. */
@RequiresApi(Build.VERSION_CODES.R)
internal fun Activity.askForScreenLock(title: String, subtitle: String? = null, onFailed: (Int) -> Unit = {}, onPassed: () -> Unit) {
    BiometricPrompt.Builder(this)
        .setTitle(title)
        .apply { subtitle?.let(::setSubtitle) }
        .setAllowedAuthenticators(SCREEN_LOCK)
        .build()
        .authenticate(CancellationSignal(), mainExecutor, object : BiometricPrompt.AuthenticationCallback() {
            override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) = onPassed()

            // Say why nothing happened, unless the user canceled or left. Android brings the text.
            override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                if (errorCode != BiometricPrompt.BIOMETRIC_ERROR_USER_CANCELED && errorCode != BiometricPrompt.BIOMETRIC_ERROR_CANCELED) {
                    Toast.makeText(this@askForScreenLock, errString, Toast.LENGTH_LONG).show()
                }
                onFailed(errorCode)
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

private val Intent.uid get() = getIntExtra("uid", -1)
private val Intent.pid get() = getIntExtra("pid", -1)
private val Intent.requestCode get() = getIntExtra("requestCode", -1)
private val Intent.app get() = getParcelableExtra<ApplicationInfo>("applicationInfo")

/**
 * Puts a request behind those that wait, or in the place of the one of the same app: an app has one at most.
 *
 * @return the request that lost its place
 */
internal fun <T> MutableList<T>.addRequest(request: T, uid: (T) -> Int): T? {
    val i = indexOfFirst { uid(it) == uid(request) }
    if (i >= 0) return set(i, request)
    add(request)
    return null
}

class RequestPermissionActivity : AppActivity() {

    // What the server sent and nobody has answered yet. The first one is on the screen.
    private val requests = ArrayList<Intent>()

    private var dialog: Dialog? = null

    /** Closes the request of an app that is removed meanwhile. Android tells Tsuyu only of some apps, the server knows all. */
    private suspend fun watchRemovals() {
        while (true) {
            delay(1000)
            val waiting = requests.toList()
            val gone = withContext(Dispatchers.IO) { waiting.filter(::isRemoved) }
            // Another one may be on the screen by now.
            val shown = requests.firstOrNull()
            requests.removeAll(gone)
            if (shown != null && shown in gone) dialog?.dismiss()
        }
    }

    private fun isRemoved(request: Intent): Boolean {
        fun uidOf(name: String, uid: Int) = ShizukuSystemApis.getPackageInfo(name, 0, uid / 100000)?.applicationInfo?.uid
        return uidOf(request.app!!.packageName, request.uid) != request.uid &&
            // Without an answer about Tsuyu itself it was the question that failed.
            uidOf(packageName, Process.myUid()) != null
    }

    /** @return false if the answer did not reach the server */
    private fun setResult(request: Intent, allowed: Boolean, onetime: Boolean, expiresIn: Long = 0, configOnly: Boolean = false): Boolean {
        requests.remove(request)
        val data = Bundle()
        data.putBoolean(REQUEST_PERMISSION_REPLY_ALLOWED, allowed)
        data.putBoolean(REQUEST_PERMISSION_REPLY_IS_ONETIME, onetime)
        if (expiresIn > 0) data.putLong(REQUEST_PERMISSION_REPLY_EXPIRES_IN_MS, expiresIn)
        if (configOnly) data.putBoolean(REQUEST_PERMISSION_REPLY_CONFIG_ONLY, true)
        return try {
            Shizuku.dispatchPermissionConfirmationResult(request.uid, request.pid, request.requestCode, data)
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
                .setMessage((getString(R.string.app_management_dialog_adb_is_limited_message, Helps.ADB_PERMISSION) +
                    "<p>" + TextUtils.htmlEncode(getString(R.string.adb_limited_allow_anyway_note)))
                    .toHtml(HtmlCompat.FROM_HTML_OPTION_TRIM_WHITESPACE))
                .setPositiveButton(android.R.string.ok, null)
                .setNeutralButton(R.string.adb_limited_allow_anyway) { _, _ -> allowAnyway = true }
                .setOnDismissListener { if (allowAnyway) onAllowAnyway() else onDeny() }
                .create()
        this.dialog = dialog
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
        lifecycleScope.launch { repeatOnLifecycle(Lifecycle.State.STARTED) { watchRemovals() } }
        receive(savedInstanceState?.getParcelableArrayList<Intent>("requests") ?: listOf(intent))
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        // Before the first dialog there is only the intent.
        if (dialog != null) outState.putParcelableArrayList("requests", ArrayList(requests))
    }

    /** Another request while one is on the screen. */
    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        receive(listOfNotNull(intent))
    }

    private fun receive(arrived: List<Intent>) {
        // Not blocking: the binder this waits for is delivered on the main thread.
        lifecycleScope.launch {
            if (withTimeoutOrNull(5000) { ShizukuStateMachine.asFlow().first { it == ShizukuStateMachine.State.RUNNING } } == null) {
                LOGGER.e("Binder not received in 5s")
            } else if (isFinishing) {
                // Too late for this screen, so the request gets one of its own.
                arrived.forEach(::startActivity)
            } else for (request in arrived) {
                // An app that may call system services can start this dialog as shell, with any name and UID in it.
                if (request.uid == -1 || request.pid == -1 || request.app == null || !UsageInsight.isFromServer(request.extras)) continue
                // An app that asks again keeps its dialog, which then answers the last request. The one before gets a no, but
                // not if it has the same code and process: the app could not tell the answers apart.
                val replaced = requests.addRequest(request) { it.uid } ?: continue
                if (replaced.pid != request.pid || replaced.requestCode != request.requestCode) setResult(replaced, allowed = false, onetime = true)
            }
            if (dialog == null) showNext()
        }
    }

    /** Asks for the request that waits longest, or leaves. Without a server nobody takes an answer. */
    private fun showNext() {
        // Called by a dialog whose screen is gone.
        if (isFinishing || isDestroyed) return
        dialog = null
        val request = requests.firstOrNull()
        if (request == null || Shizuku.getBinder()?.isBinderAlive != true) {
            finish()
            return
        }
        val app = request.app!!
        val label = try {
            sanitizeLabel(app.loadLabel(packageManager))
        } catch (e: Exception) {
            ""
        }.ifEmpty { app.packageName }

        // "Block new requests": the server answers itself. Right after its start it may not know the setting yet.
        if (ShizukuSettings.getBlockRequests()) {
            if (setResult(request, allowed = false, onetime = true)) ActivityLog.add(ActivityLog.Event.REQUEST_BLOCKED, label)
            showNext()
            return
        }

        val canGrant = checkSelfPermission(
            onDeny = {
                // Another app is first when this one was removed.
                requests.firstOrNull()?.takeIf { it.uid == request.uid }?.let { setResult(it, allowed = false, onetime = true) }
                showNext()
            },
            onAllowAnyway = { showRequest(request.uid, label, app.packageName, configOnly = true) }
        )
        if (canGrant) showRequest(request.uid, label, app.packageName, configOnly = false)
    }

    override fun onDestroy() {
        // Who still waits gets a no that is not stored.
        if (isFinishing) requests.toList().forEach { setResult(it, allowed = false, onetime = true) }
        super.onDestroy()
    }

    /** Where the app came from, how new it is and who signed it, so that an impostor stands out. */
    private fun ConfirmationDialogBinding.showDetails(packageName: String, userId: Int) {
        details.show(readAppDetails(this@RequestPermissionActivity, packageName, userId) ?: return)
        title.updatePadding(bottom = (8 * resources.displayMetrics.density).toInt())
    }

    /** [configOnly]: "Allow all the time" is stored without the runtime permission. The limited grants never use it. */
    private fun showRequest(uid: Int, label: String, packageName: String, configOnly: Boolean) {
        // The log gets the answer only if it reached the server: a dead service has granted nothing.
        fun answer(event: ActivityLog.Event, detail: String, allowed: Boolean, onetime: Boolean, expiresIn: Long = 0, configOnly: Boolean = false) {
            // The screen lock can answer late, when the dialog of another app is on the screen or the screen has turned.
            val request = requests.firstOrNull()?.takeIf { it.uid == uid && !isDestroyed } ?: return
            // The template for new apps first, so the app never has more. If it can't be stored, the request is denied.
            if (allowed && !ScopeTemplates.applyToNewApp(packageName, uid)) {
                setResult(request, allowed = false, onetime = true)
                Toast.makeText(this, R.string.scopes_not_saved, Toast.LENGTH_LONG).show()
            } else if (setResult(request, allowed, onetime, expiresIn, configOnly)) {
                if (allowed) ScopeTemplates.markKnown(packageName, uid)
                ActivityLog.add(event, detail)
            } else {
                Toast.makeText(this, getString(R.string.home_status_service_not_running, getString(R.string.service_name)), Toast.LENGTH_LONG).show()
            }
            dialog?.dismiss()
        }
        val guard = TapGuard()
        fun View.onTap(action: () -> Unit) = setOnClickListener { if (guard.counts(SystemClock.uptimeMillis())) action() }
        val binding = ConfirmationDialogBinding.inflate(layoutInflater).apply {
            // Only what gives access: denying always works.
            for (button in listOf(button1, buttonFiveMinutes, buttonCustom, buttonOneHour, buttonOneTime)) {
                button.refuseCoveredTaps(anywhere = true) { coveredHint.isVisible = true }
            }
            button1.onTap {
                confirmWithScreenLock(label) {
                    answer(ActivityLog.Event.REQUEST_ALLOWED, label, allowed = true, onetime = false, configOnly = configOnly)
                }
            }
            // The log names the kind of a limited grant with the text of its button.
            buttonFiveMinutes.onTap {
                confirmWithScreenLock(label) {
                    answer(ActivityLog.Event.REQUEST_ALLOWED, "$label (${buttonFiveMinutes.text})", allowed = true, onetime = true, expiresIn = 5 * MINUTE_MS)
                }
            }
            buttonCustom.onTap {
                askMinutes { minutes ->
                    val time = MeasureFormat.getInstance(resources.configuration.locales[0], MeasureFormat.FormatWidth.SHORT)
                        .format(Measure(minutes, MeasureUnit.MINUTE))
                    confirmWithScreenLock(label) {
                        answer(ActivityLog.Event.REQUEST_ALLOWED, "$label ($time)", allowed = true, onetime = true, expiresIn = minutes * MINUTE_MS)
                    }
                }
            }
            buttonOneHour.onTap {
                confirmWithScreenLock(label) {
                    answer(ActivityLog.Event.REQUEST_ALLOWED, "$label (${buttonOneHour.text})", allowed = true, onetime = true, expiresIn = ONE_HOUR_MS)
                }
            }
            buttonOneTime.onTap {
                confirmWithScreenLock(label) {
                    answer(ActivityLog.Event.REQUEST_ALLOWED, "$label (${buttonOneTime.text})", allowed = true, onetime = true)
                }
            }
            button3.onTap {
                answer(ActivityLog.Event.REQUEST_DENIED, label, allowed = false, onetime = true)
            }
            // Not one-time: the server stores the denial and answers later requests without a dialog.
            buttonDenyAlways.onTap {
                answer(ActivityLog.Event.REQUEST_DENIED, "$label (${buttonDenyAlways.text})", allowed = false, onetime = false)
            }
            title.text = HtmlCompat.fromHtml(getString(R.string.permission_warning_template,
                    TextUtils.htmlEncode(BidiFormatter.getInstance().unicodeWrap(label)), getString(R.string.permission_group_description)))
            showDetails(packageName, uid / 100000)
        }

        val dialog = AppAlertDialogBuilder(this)
                .setView(binding.root)
                .setCancelable(false)
                .setOnDismissListener { showNext() }
                .create()
        this.dialog = dialog
        dialog.setCanceledOnTouchOutside(false)
        // Not from show() on: that runs before the window is drawn, or behind the lock screen.
        dialog.window?.decorView?.viewTreeObserver?.run {
            // Without the focus something may lie on top, so then a tap has to hit the dialog itself.
            binding.root.filterTouchesWhenObscured = true
            addOnWindowFocusChangeListener { focused ->
                guard.onFocus(focused, SystemClock.uptimeMillis())
                binding.root.filterTouchesWhenObscured = !focused
            }
            addOnDrawListener { guard.onDraw(SystemClock.uptimeMillis()) }
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            dialog.window?.setHideOverlayWindows(true)
        }
        dialog.show()
        // The layout of the dialog refuses such taps as well, and would take them from the buttons, which say why.
        generateSequence(binding.root.parent as? View) { it.parent as? View }.forEach { it.filterTouchesWhenObscured = false }
    }
}
