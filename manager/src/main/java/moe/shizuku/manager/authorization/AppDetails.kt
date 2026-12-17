package moe.shizuku.manager.authorization

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.pm.InstallSourceInfo
import android.os.Build
import android.os.IBinder
import android.text.format.DateUtils
import android.widget.Toast
import androidx.core.content.ContextCompat
import androidx.core.view.isVisible
import com.google.android.material.color.MaterialColors
import moe.shizuku.manager.R
import moe.shizuku.manager.databinding.AppDetailsBinding
import moe.shizuku.manager.utils.Backup
import moe.shizuku.manager.utils.ShizukuSystemApis
import rikka.shizuku.ShizukuBinderWrapper
import rikka.shizuku.SystemServiceHelper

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

/** Where an app came from, how new it is and who signed it, so that an impostor stands out. */
internal class AppDetails(val source: String, val installed: Long, val fingerprint: String?)

/** Asks the server, so it may block: the scopes dialog reads it off the main thread. Null if the app is unknown. */
internal fun readAppDetails(context: Context, packageName: String, userId: Int): AppDetails? {
    val pi = Backup.packageInfo(packageName, userId) ?: return null
    val source = installerOf(packageName, userId).fold({ installer ->
        installer?.let {
            ShizukuSystemApis.getPackageInfo(it, 0, userId)?.applicationInfo
                ?.let { ai -> sanitizeLabel(ai.loadLabel(context.packageManager)) }?.ifEmpty { null } ?: it
        } ?: context.getString(R.string.request_detail_source_unknown)
    }, { context.getString(R.string.request_detail_source_unavailable) })
    val fingerprint = Backup.signers(pi).firstOrNull()?.uppercase()?.chunked(2)?.joinToString(":")
    return AppDetails(source, pi.firstInstallTime, fingerprint)
}

/** Fills the block of the request and scopes dialogs. An install of less than a day gets a warning. */
internal fun AppDetailsBinding.show(details: AppDetails) {
    val context = root.context
    root.isVisible = true
    detailSource.text = context.getString(R.string.request_detail_source, details.source)

    val now = System.currentTimeMillis()
    detailInstalled.text = context.getString(R.string.request_detail_installed,
        DateUtils.getRelativeTimeSpanString(details.installed, now, DateUtils.MINUTE_IN_MILLIS))
    if (now - details.installed < DateUtils.DAY_IN_MILLIS) {
        val size = (18 * context.resources.displayMetrics.density).toInt()
        val warning = ContextCompat.getDrawable(context, R.drawable.ic_warning_24)!!.mutate().apply {
            setTint(MaterialColors.getColor(detailInstalled, R.attr.goldColor))
            setBounds(0, 0, size, size)
        }
        detailInstalled.setCompoundDrawablesRelative(warning, null, null, null)
        detailInstalled.setTextColor(MaterialColors.getColor(detailInstalled, android.R.attr.textColorPrimary))
    }

    val fingerprint = details.fingerprint
    if (fingerprint == null) {
        detailSignature.isVisible = false
        return
    }
    detailSignature.text = context.getString(R.string.request_detail_signature, fingerprint.take(11) + "…")
    detailSignature.setOnClickListener {
        context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("SHA-256", fingerprint))
        Toast.makeText(context, R.string.toast_copied_to_clipboard, Toast.LENGTH_SHORT).show()
    }
    detailSignature.setOnLongClickListener { it.performClick() }
}
