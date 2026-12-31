package moe.shizuku.manager.legacy

import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.text.TextUtils
import moe.shizuku.manager.app.AppAlertDialogBuilder
import moe.shizuku.manager.MainActivity
import moe.shizuku.manager.R
import moe.shizuku.manager.app.AppActivity
import moe.shizuku.manager.authorization.sanitizeLabel
import moe.shizuku.manager.ktx.toHtml
import rikka.html.text.HtmlCompat

class LegacyIsNotSupportedActivity : AppActivity() {

    companion object {

        /**
         * Activity result: user denied request (only API pre-23).
         */
        private inline val RESULT_CANCELED get() = Activity.RESULT_CANCELED

        /**
         * Activity result: error, such as manager app itself not authorized.
         */
        private const val RESULT_ERROR = 1
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val callingComponent = callingActivity
        if (callingComponent == null) {
            setResult(RESULT_CANCELED)
            finish()
            return
        }

        val ai = try {
            packageManager.getApplicationInfo(callingComponent.packageName, PackageManager.GET_META_DATA)
        } catch (e: Throwable) {
            finish()
            return
        }

        val label = try {
            sanitizeLabel(ai.loadLabel(packageManager))
        } catch (e: Exception) {
            ""
        }.ifEmpty { ai.packageName }
        val htmlLabel = TextUtils.htmlEncode(label)

        val v3Support = ai.metaData?.getBoolean("moe.shizuku.client.V3_SUPPORT") == true
        if (v3Support) {
            AppAlertDialogBuilder(this)
                    .setTitle(getString(R.string.dialog_requesting_legacy_title, label))
                    .setMessage(getString(R.string.dialog_requesting_legacy_message, htmlLabel).toHtml(HtmlCompat.FROM_HTML_OPTION_TRIM_WHITESPACE))
                    .setPositiveButton(android.R.string.ok, null)
                    .setNeutralButton(R.string.dialog_requesting_legacy_button_open_shizuku) { _, _ ->
                        startActivity(Intent(this, MainActivity::class.java)
                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    }
                    .setOnDismissListener {
                        setResult(RESULT_ERROR)
                        finish()
                    }
                    .setCancelable(false)
                    .show()
        } else {
            AppAlertDialogBuilder(this)
                    .setTitle(getString(R.string.dialog_legacy_not_support_title, label))
                    .setMessage(getString(R.string.dialog_legacy_not_support_message, htmlLabel).toHtml(HtmlCompat.FROM_HTML_OPTION_TRIM_WHITESPACE))
                    .setPositiveButton(android.R.string.ok, null)
                    .setOnDismissListener {
                        setResult(RESULT_ERROR)
                        finish()
                    }
                    .setCancelable(false)
                    .show()
        }
    }
}
