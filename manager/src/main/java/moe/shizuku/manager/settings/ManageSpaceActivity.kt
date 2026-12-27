package moe.shizuku.manager.settings

import android.app.ActivityManager
import android.os.Build
import moe.shizuku.manager.R
import moe.shizuku.manager.ShizukuSettings
import moe.shizuku.manager.app.AppActivity
import moe.shizuku.manager.app.AppAlertDialogBuilder
import moe.shizuku.manager.authorization.askForScreenLock
import moe.shizuku.manager.authorization.isDeviceSecure

/**
 * Android opens this in place of clearing the storage of Tsuyu itself. Both locks of Tsuyu would be gone with it, so with
 * one of them on it takes the screen lock. Otherwise it is the question that Android asks for other apps.
 */
class ManageSpaceActivity : AppActivity() {

    private var asked = false

    override fun onResume() {
        super.onResume()
        if (asked) return
        asked = true
        val title = textOfAndroid("clear_data_dlg_title") ?: getString(R.string.scope_app_data)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && (ShizukuSettings.getAppLock() || ShizukuSettings.getConfirmGrants()) &&
            isDeviceSecure()
        ) {
            askForScreenLock(title, getString(R.string.app_name), onFailed = { finish() }, onPassed = ::clear)
            return
        }
        AppAlertDialogBuilder(this)
            .setTitle(title)
            .setMessage(textOfAndroid("clear_data_dlg_text"))
            .setPositiveButton(android.R.string.ok) { _, _ -> clear() }
            .setNegativeButton(android.R.string.cancel, null)
            .setOnDismissListener { finish() }
            .show()
    }

    // Ends this process as well.
    private fun clear() {
        getSystemService(ActivityManager::class.java).clearApplicationUserData()
    }

    // Not every manufacturer has kept them.
    private fun textOfAndroid(name: String): String? = runCatching {
        packageManager.getResourcesForApplication("com.android.settings").run { getString(getIdentifier(name, "string", "com.android.settings")) }
    }.getOrNull()
}
