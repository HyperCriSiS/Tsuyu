package moe.shizuku.manager.receiver

import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import moe.shizuku.manager.MainActivity
import moe.shizuku.manager.R
import moe.shizuku.manager.ShizukuSettings
import moe.shizuku.manager.utils.AutomationPins
import moe.shizuku.manager.utils.Backup
import java.security.MessageDigest

abstract class AuthenticatedReceiver : BroadcastReceiver() {

    companion object {
        private const val CHANNEL_ID = "auth_errors"
        private const val NOTIFICATION_ID = 1450
        private const val NOTIFY_INTERVAL_MS = 60_000L

        // Any app can send these broadcasts, so failures are reported at most once per interval.
        private var nextNotifyAt = 0L
    }

    final override fun onReceive(context: Context, intent: Intent) {
        // Throws up to Android 12 if an app sends an extra of a class that Tsuyu does not know.
        val authToken = runCatching { intent.getStringExtra("auth") }.getOrNull()
        val expectedToken = ShizukuSettings.getAuthToken()

        if (authToken.isNullOrEmpty()) {
            context.notify(
                R.string.notification_auth_missing_title,
                R.string.notification_auth_missing_message
            )
        } else if (!MessageDigest.isEqual(
                authToken.toByteArray(),
                expectedToken.orEmpty().toByteArray()
            )
        ) {
            context.notify(
                R.string.notification_auth_invalid_title,
                R.string.notification_auth_invalid_message
            )
        } else if (!signerAccepted(context)) {
            context.notify(
                R.string.notification_auth_signer_title,
                R.string.notification_auth_signer_message
            )
        } else {
            onAuthenticated(context, intent)
        }
    }

    // Android names the sender only from Android 14 on and only if the sender shares its identity. Such an
    // app is bound to its signer, so another app of the same name does not pass with the token alone.
    private fun signerAccepted(context: Context): Boolean {
        val sender = (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) sentFromPackage else null) ?: return true
        val signers = runCatching {
            Backup.signers(context.packageManager.getPackageInfo(sender, PackageManager.GET_SIGNING_CERTIFICATES))
        }.getOrDefault(emptyList())
        return AutomationPins.accept(ShizukuSettings.getLocalPreferences(), sender, signers)
    }

    private fun Context.notify(title: Int, message: Int) {
        val now = SystemClock.elapsedRealtime()
        if (now < nextNotifyAt) return
        nextNotifyAt = now + NOTIFY_INTERVAL_MS

        val titleStr = getString(title)
        val messageStr = getString(message)

        ShizukuReceiverStarter.createChannel(this, CHANNEL_ID, getString(R.string.notification_channel_auth_errors), NotificationManager.IMPORTANCE_HIGH)
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

        val launchIntent = Intent(this, MainActivity::class.java).apply {
            addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or 
                Intent.FLAG_ACTIVITY_CLEAR_TOP or
                Intent.FLAG_ACTIVITY_SINGLE_TOP
            )
        }
        val launchPendingIntent = PendingIntent.getActivity(
            this, 0, launchIntent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle(titleStr)
            .setContentText(messageStr)
            .setContentIntent(launchPendingIntent)
            .setAutoCancel(true)
            .setSmallIcon(R.drawable.ic_system_icon)
            .build()

        nm.notify(NOTIFICATION_ID, notification)
    }

    abstract fun onAuthenticated(context: Context, intent: Intent)
}