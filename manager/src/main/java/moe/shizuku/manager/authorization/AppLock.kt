package moe.shizuku.manager.authorization

import android.app.KeyguardManager
import android.content.Context
import android.hardware.biometrics.BiometricPrompt
import android.os.Build
import android.os.SystemClock
import androidx.annotation.RequiresApi
import moe.shizuku.manager.R
import moe.shizuku.manager.app.AppActivity

/**
 * Whether the user has passed the screen lock to see the screens of Tsuyu. Kept in memory only, so a new process
 * asks. A short way out, to pair, to pick a folder or to answer Android, does not ask again.
 */
internal object AppLock {
    private const val GRACE_MS = 60 * 1000L
    private var passed = false
    private var visible = 0
    private var leftAt = 0L

    fun onScreenStarted(now: Long) {
        if (visible++ == 0 && now - leftAt >= GRACE_MS) passed = false
    }

    fun onScreenStopped(now: Long) {
        if (--visible == 0) leftAt = now
    }

    fun pass(now: Long) {
        passed = true
        leftAt = now
    }

    fun isPassed() = passed
}

/**
 * Whether the device has a PIN, a pattern or a password, without which nothing is locked. Not [hasScreenLock]: it counts
 * a sensor that Android does not find as one, and then nobody would get into Tsuyu.
 */
internal fun Context.isDeviceSecure() = getSystemService(KeyguardManager::class.java).isDeviceSecure

/**
 * Covers the screens of Tsuyu and their dialogs until the user has passed the screen lock. Has nothing of its own
 * to show: the question comes from Android, and saying no leaves the app.
 */
@RequiresApi(Build.VERSION_CODES.R)
class LockActivity : AppActivity() {

    private var asking = false

    override fun onResume() {
        super.onResume()
        // Without a screen lock Android could only refuse, and nobody would get into Tsuyu any more.
        if (AppLock.isPassed() || !isDeviceSecure()) return finish()
        if (asking) return
        asking = true
        askForScreenLock(getString(R.string.app_name), onFailed = { error ->
            asking = false
            // Android takes the question away with the screen. It comes again with the next onResume.
            if (error != BiometricPrompt.BIOMETRIC_ERROR_CANCELED) moveTaskToBack(true)
        }) {
            AppLock.pass(SystemClock.elapsedRealtime())
            finish()
        }
    }
}
