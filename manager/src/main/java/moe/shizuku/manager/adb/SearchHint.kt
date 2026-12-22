package moe.shizuku.manager.adb

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import moe.shizuku.manager.R
import moe.shizuku.manager.utils.TrustedWifi

/** How long a search for wireless debugging goes on before it says what to check. The search itself never ends for that. */
const val SEARCH_HINT_MS = 30_000L

/** What on this device keeps a search for wireless debugging from finding anything, null when nothing stands out. */
fun searchHint(context: Context): Int? {
    val cm = context.getSystemService(ConnectivityManager::class.java)
    return when {
        cm.getNetworkCapabilities(cm.activeNetwork)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true -> R.string.search_hint_vpn
        !TrustedWifi.isOnWifi(context) -> R.string.home_check_no_wifi_summary
        else -> null
    }
}
