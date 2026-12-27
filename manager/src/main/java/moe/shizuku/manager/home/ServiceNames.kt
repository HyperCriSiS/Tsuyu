package moe.shizuku.manager.home

import android.content.Context
import android.os.Build
import android.text.SpannableString
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.RelativeSizeSpan
import com.google.android.material.color.MaterialColors
import moe.shizuku.manager.R

/**
 * What the system services stand for that apps use most, by interface. The others keep only their technical
 * name. A name says the most an app can do there, because the user decides by it.
 */
internal val SERVICE_NAMES = mapOf(
    "android.content.pm.IPackageManager" to R.string.service_package,
    "android.content.pm.IPackageInstaller" to R.string.service_installer,
    "android.app.IActivityManager" to R.string.service_activity,
    "android.app.IActivityTaskManager" to R.string.service_activity_task,
    "com.android.internal.app.IAppOpsService" to R.string.service_appops,
    "android.permission.IPermissionManager" to R.string.service_permission,
    "android.content.IContentProvider" to R.string.service_content,
    "android.hardware.input.IInputManager" to R.string.service_input,
    "android.view.IWindowManager" to R.string.service_window,
    "android.hardware.display.IDisplayManager" to R.string.service_display,
    "android.app.INotificationManager" to R.string.service_notification,
    "android.net.IConnectivityManager" to R.string.service_connectivity,
    "android.net.wifi.IWifiManager" to R.string.service_wifi,
    "com.android.internal.telephony.ITelephony" to R.string.service_phone,
    "com.android.internal.telephony.ISms" to R.string.service_sms,
)

/** What an app can do there besides, which has a name of its own in the dialog already. */
private fun alsoAllows(service: String) = when {
    service == "android.app.IActivityManager" -> R.string.scope_app_data
    // Moved to the IPermissionManager with Android 11.
    service == "android.content.pm.IPackageManager" && Build.VERSION.SDK_INT < Build.VERSION_CODES.R -> R.string.service_permission
    else -> null
}

/** The [service] for a list: what it stands for, with the technical name small below, or that name alone. */
internal fun serviceLabel(context: Context, service: String): CharSequence {
    val name = listOfNotNull(SERVICE_NAMES[service], alsoAllows(service)).ifEmpty { return service }
        .joinToString(" · ", transform = context::getString)
    return SpannableString("$name\n$service").apply {
        setSpan(RelativeSizeSpan(0.8f), name.length, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        setSpan(ForegroundColorSpan(MaterialColors.getColor(context, com.google.android.material.R.attr.colorOnSurfaceVariant, 0)),
            name.length, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
    }
}
