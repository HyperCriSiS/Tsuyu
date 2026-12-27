package moe.shizuku.manager.starter

import android.content.Context
import android.content.Intent
import android.os.Build
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.util.concurrent.TimeoutException
import javax.net.ssl.SSLHandshakeException
import javax.net.ssl.SSLProtocolException
import moe.shizuku.manager.MainActivity
import moe.shizuku.manager.R
import moe.shizuku.manager.ShizukuSettings
import moe.shizuku.manager.adb.AdbKeyException
import moe.shizuku.manager.adb.AdbPairingTutorialActivity
import moe.shizuku.manager.settings.DiagnosticsActivity
import moe.shizuku.manager.utils.Diagnostics
import moe.shizuku.manager.utils.EnvironmentUtils
import moe.shizuku.manager.utils.SettingsPage

// With a text for the log: a release build shortens the name of the class.
class NotRootedException : Exception("Root access was not granted, or the device is not rooted")

/** The start command ran, but no server handed over its binder. */
class NoBinderException : TimeoutException("Failed to receive binder within 1 minute")

/**
 * What an error of a start or of pairing means for the user, and the one thing that helps. Only errors with a
 * certain cause have an entry of their own: a wrong cause is worse than none.
 */
enum class StartFailure(val message: Int, val remedy: Remedy?) {
    KEY(R.string.adb_error_key_store, null),
    NO_ROOT(R.string.start_with_root_failed, null),
    UNREACHABLE(R.string.cannot_connect_port, Remedy.DIAGNOSTICS),
    NOT_PAIRED(R.string.adb_pair_required, Remedy.PAIR),
    // ColorOS and realme UI keep the server from reaching apps until this setting is on.
    NO_BINDER_OPPO(R.string.start_failed_no_binder_oppo, Remedy.DEVELOPER_OPTIONS),
    NO_BINDER(R.string.start_failed_no_binder, Remedy.DIAGNOSTICS),
    OTHER(R.string.start_failed_other, Remedy.DIAGNOSTICS);

    enum class Remedy(val label: Int) {
        PAIR(R.string.button_pair),
        DIAGNOSTICS(R.string.diagnostics_title),
        DEVELOPER_OPTIONS(R.string.development_settings);

        fun intent(context: Context): Intent = when (this) {
            PAIR -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && !EnvironmentUtils.isTelevision() && !ShizukuSettings.getLegacyPairing())
                Intent(context, AdbPairingTutorialActivity::class.java)
            // The other ways to pair need the home screen.
            else Intent(context, MainActivity::class.java)
            DIAGNOSTICS -> Intent(context, DiagnosticsActivity::class.java)
            DEVELOPER_OPTIONS -> SettingsPage.Developer.Start.buildIntent(context)
        }
    }

    companion object {
        fun of(error: Throwable?, manufacturer: String = Build.MANUFACTURER): StartFailure = when (error) {
            is AdbKeyException -> KEY
            is NotRootedException -> NO_ROOT
            is SocketTimeoutException, is ConnectException -> UNREACHABLE
            // adbd refuses the certificate of an app it does not know.
            is SSLProtocolException, is SSLHandshakeException -> NOT_PAIRED
            is NoBinderException -> if (Diagnostics.vendor(manufacturer) == Diagnostics.Vendor.OPPO) NO_BINDER_OPPO else NO_BINDER
            else -> OTHER
        }
    }
}
