package moe.shizuku.manager.authorization

import moe.shizuku.manager.utils.UserHandleCompat
import android.graphics.Rect
import kotlinx.coroutines.CompletableDeferred
import kotlin.concurrent.thread
import java.util.concurrent.Executors
import java.util.concurrent.ExecutorService
import androidx.core.view.isInvisible
import android.os.Looper
import android.os.Handler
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

/** Names the user or profile of an app that is not in the own one, where the same app may be as well. */
internal fun labelWithUser(label: String, userId: Int, ownUserId: Int, userName: (Int) -> String?): String {
    if (userId == ownUserId) return label
    val user = userName(userId)
    return if (user == null) "$label ($userId)" else "$label - $user ($userId)"
}

internal fun labelWithUser(label: String, uid: Int): String =
    labelWithUser(label, UserHandleCompat.getUserId(uid), UserHandleCompat.myUserId()) {
        runCatching { ShizukuSystemApis.getUserInfo(it).name }.getOrNull()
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

/** Explains that adb may not grant runtime permissions here and offers "Allow anyway". Not shown yet. */
internal fun Context.adbLimitedDialog(onAllowAnyway: () -> Unit): AlertDialog = AppAlertDialogBuilder(this)
    .setTitle(R.string.app_management_dialog_adb_is_limited_title)
    .setMessage((getString(R.string.app_management_dialog_adb_is_limited_message, Helps.ADB_PERMISSION) +
        "<p>" + TextUtils.htmlEncode(getString(R.string.adb_limited_allow_anyway_note)))
        .toHtml(HtmlCompat.FROM_HTML_OPTION_TRIM_WHITESPACE))
    .setPositiveButton(android.R.string.ok, null)
    .setNeutralButton(R.string.adb_limited_allow_anyway) { _, _ -> onAllowAnyway() }
    .create().apply {
        setOnShowListener { findViewById<TextView>(android.R.id.message)?.movementMethod = LinkMovementMethod.getInstance() }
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

    // What the dialog of the first request shows is being read.
    private var asking = false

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

    /**
     * Off the main thread: a server that hangs must not freeze the dialog.
     *
     * @param prepare runs before, and turns the answer into a no if it fails
     * @param done    gets on the main thread whether the answer reached the server as it was given
     */
    private fun setResult(
        request: Intent, allowed: Boolean, onetime: Boolean, expiresIn: Long = 0, configOnly: Boolean = false,
        prepare: () -> Boolean = { true }, done: (Answer) -> Unit = {},
    ) {
        requests.remove(request)
        ANSWERS.execute {
            val answer = when {
                !prepare() -> Answer.NOT_PREPARED.also { send(request, allowed = false, onetime = true) }
                send(request, allowed, onetime, expiresIn, configOnly) -> Answer.SENT
                else -> Answer.NOT_SENT
            }
            Handler(Looper.getMainLooper()).post { done(answer) }
        }
    }

    private enum class Answer { SENT, NOT_SENT, NOT_PREPARED }

    /** @return false if the answer did not reach the server */
    private fun send(request: Intent, allowed: Boolean, onetime: Boolean, expiresIn: Long = 0, configOnly: Boolean = false): Boolean {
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

    /** See [adbLimitedDialog]. One of the callbacks runs later. */
    private fun explainLimits(onDeny: () -> Unit, onAllowAnyway: () -> Unit) {
        var allowAnyway = false
        val dialog = adbLimitedDialog { allowAnyway = true }
        dialog.setIcon(R.drawable.ic_logo)
        dialog.setTitle("${getString(R.string.service_name)}: ${getString(R.string.app_management_dialog_adb_is_limited_title)}")
        dialog.setOnDismissListener { if (allowAnyway) onAllowAnyway() else onDeny() }
        this.dialog = dialog
        try {
            dialog.show()
        } catch (ignored: Throwable) {
            onDeny()
        }
    }

    /** Asks for the minutes of a custom grant. Nothing happens if the dialog is canceled or the input is no valid time. */
    private fun askMinutes(onChosen: (Int) -> Unit) {
        val pad = (24 * resources.displayMetrics.density).toInt()
        val input = EditText(this).apply { inputType = InputType.TYPE_CLASS_NUMBER; hint = "1-$MAX_CUSTOM_MINUTES" }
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
        outState.putParcelableArrayList("requests", ArrayList(requests + arriving))
    }

    /** Another request while one is on the screen. */
    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        receive(listOfNotNull(intent))
    }

    /** Requests that still wait for the binder. */
    private val arriving = mutableListOf<Intent>()

    private fun receive(arrived: List<Intent>) {
        arriving += arrived
        // Not blocking: the binder this waits for is delivered on the main thread.
        lifecycleScope.launch {
            val running = withTimeoutOrNull(5000) { ShizukuStateMachine.asFlow().first { it == ShizukuStateMachine.State.RUNNING } } != null
            // An app that may call system services can start this dialog as shell, with any name and UID in it.
            // Not on the main thread: with a new token this asks the server, which may hang.
            val checked = CompletableDeferred<List<Intent>>()
            if (running) thread { checked.complete(arrived.filter { UsageInsight.isFromServer(it.extras) }) }
            val genuine = if (running) withTimeoutOrNull(READ_LIMIT_MS) { checked.await() } else null
            if (!running) {
                arriving -= arrived.toSet()
                LOGGER.e("Binder not received in 5s")
            } else if (isFinishing) {
                arriving -= arrived.toSet()
                // Too late for this screen, so the request gets one of its own.
                arrived.forEach(::startActivity)
            } else if (genuine == null) {
                arriving -= arrived.toSet()
                tellNoAnswer()
            } else for (request in arrived) {
                arriving -= request
                if (request.uid == -1 || request.pid == -1 || request.app == null || request !in genuine) continue
                // An app that asks again keeps its dialog, which then answers the last request. The one before gets a no, but
                // not if it has the same code and process: the app could not tell the answers apart.
                val replaced = requests.addRequest(request) { it.uid } ?: continue
                if (replaced.pid != request.pid || replaced.requestCode != request.requestCode) setResult(replaced, allowed = false, onetime = true)
            }
            if (dialog == null && !asking) showNext()
        }
    }

    private fun tellNoAnswer() = Toast.makeText(applicationContext,
        getString(R.string.home_status_service_not_running, getString(R.string.service_name)), Toast.LENGTH_LONG).show()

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
            setResult(request, allowed = false, onetime = true) {
                if (it == Answer.SENT) ActivityLog.add(ActivityLog.Event.REQUEST_BLOCKED, label)
            }
            showNext()
            return
        }

        // Read before the dialog shows, because its buttons must not move later, and off the main thread, because the
        // server may hang. Then nobody takes an answer either.
        asking = true
        lifecycleScope.launch {
            val read = CompletableDeferred<Triple<String, Boolean, AppDetails?>?>()
            thread {
                read.complete(runCatching {
                    Triple(
                        labelWithUser(label, request.uid),
                        Shizuku.checkRemotePermission("android.permission.GRANT_RUNTIME_PERMISSIONS") == PackageManager.PERMISSION_GRANTED,
                        // Without the details of one app the others still get their answer.
                        runCatching { readAppDetails(applicationContext, app.packageName, request.uid / 100000) }.getOrNull(),
                    )
                }.getOrNull())
            }
            val answer = withTimeoutOrNull(READ_LIMIT_MS) { read.await() }
            asking = false
            if (answer == null) {
                tellNoAnswer()
                finish()
            }
            // The app may be gone by now, or have asked again.
            else if (requests.firstOrNull() !== request) showNext()
            else ask(request, answer.first, answer.second, answer.third)
        }
    }

    private fun ask(request: Intent, label: String, canGrant: Boolean, details: AppDetails?) {
        val packageName = request.app!!.packageName
        if (canGrant) showRequest(request.uid, label, packageName, details, configOnly = false)
        else explainLimits(
            onDeny = {
                // Another app is first when this one was removed.
                requests.firstOrNull()?.takeIf { it.uid == request.uid }?.let { setResult(it, allowed = false, onetime = true) }
                showNext()
            },
            onAllowAnyway = { showRequest(request.uid, label, packageName, details, configOnly = true) }
        )
    }

    override fun onDestroy() {
        // Who still waits gets a no that is not stored.
        if (isFinishing) requests.toList().forEach { setResult(it, allowed = false, onetime = true) }
        super.onDestroy()
    }

    /** Where the app came from, how new it is and who signed it, so that an impostor stands out. */
    private fun ConfirmationDialogBinding.showDetails(appDetails: AppDetails?) {
        details.show(appDetails ?: return)
        title.updatePadding(bottom = (8 * resources.displayMetrics.density).toInt())
    }

    /** [configOnly]: "Allow all the time" is stored without the runtime permission. The limited grants never use it. */
    private fun showRequest(uid: Int, label: String, packageName: String, details: AppDetails?, configOnly: Boolean) {
        // The log gets the answer only if it reached the server: a dead service has granted nothing.
        fun answer(event: ActivityLog.Event, detail: String, allowed: Boolean, onetime: Boolean, expiresIn: Long = 0, configOnly: Boolean = false) {
            // The screen lock can answer late, when the dialog of another app is on the screen or the screen has turned.
            val request = requests.firstOrNull()?.takeIf { it.uid == uid && !isDestroyed } ?: return
            // The template for new apps first, so the app never has more. If it can't be stored, the request is denied.
            setResult(request, allowed, onetime, expiresIn, configOnly, prepare = { !allowed || ScopeTemplates.applyToNewApp(packageName, uid) }) {
                when (it) {
                    Answer.SENT -> {
                        if (allowed) ScopeTemplates.markKnown(packageName, uid)
                        ActivityLog.add(event, detail)
                    }
                    Answer.NOT_PREPARED -> Toast.makeText(applicationContext, getString(R.string.scopes_not_saved), Toast.LENGTH_LONG).show()
                    Answer.NOT_SENT -> tellNoAnswer()
                }
            }
            dialog?.dismiss()
        }
        val guard = TapGuard()
        fun View.onTap(action: () -> Unit) = setOnClickListener { if (guard.counts(SystemClock.uptimeMillis())) action() }
        val binding = ConfirmationDialogBinding.inflate(layoutInflater).apply {
            // Only what gives access: denying always works.
            // The hint has its place from the start, or it would push another answer under the finger.
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) coveredHint.isInvisible = true
            // The list only minds a window right over the switch, and some windows of other apps are always there.
            coveredHint.text = "${getString(R.string.covered_tap)} ${getString(R.string.covered_tap_list)}"
            for (button in listOf(button1, buttonFiveMinutes, buttonCustom, buttonOneHour, buttonOneTime)) {
                button.refuseCoveredTaps(anywhere = true, tell = {
                    coveredHint.isVisible = true
                    // With large text it may be scrolled out of sight.
                    coveredHint.requestRectangleOnScreen(Rect(0, 0, coveredHint.width, coveredHint.height))
                }, free = { coveredHint.isInvisible = true })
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
            showDetails(details)
        }

        val dialog = AppAlertDialogBuilder(this)
                .setView(binding.root)
                .setCancelable(false)
                .setOnDismissListener { showNext() }
                .create()
        this.dialog = dialog
        dialog.setCanceledOnTouchOutside(false)
        // Not from show() on: that runs before the window is drawn, or behind the lock screen.
        // Denying works also below another window.
        dialog.window?.decorView?.filterTouchesWhenObscured = false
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

    private companion object {
        /** One after another, as they were given. */
        val ANSWERS: ExecutorService = Executors.newSingleThreadExecutor()
        const val READ_LIMIT_MS = 5_000L
    }
}
