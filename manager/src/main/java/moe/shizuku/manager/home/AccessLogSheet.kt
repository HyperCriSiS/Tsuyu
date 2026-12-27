package moe.shizuku.manager.home

import android.content.Context
import android.view.LayoutInflater
import android.widget.LinearLayout
import androidx.core.view.isVisible
import androidx.core.widget.NestedScrollView
import com.google.android.material.bottomsheet.BottomSheetDialog
import moe.shizuku.manager.R
import moe.shizuku.manager.authorization.sanitizeLabel
import moe.shizuku.manager.databinding.HomeRowBinding
import moe.shizuku.manager.databinding.HomeSectionBinding
import moe.shizuku.manager.utils.UsageInsight
import rikka.shizuku.server.ServerConstants

/** A sheet with what the app used through Tsuyu since the service started: names, counts and times only. */
fun showAccessLog(context: Context, label: CharSequence, uid: Int, packageName: String) {
    val inflater = LayoutInflater.from(context)
    val sheet = HomeSectionBinding.inflate(inflater)
    // The app may use another language than the system, so format with the app's locale.
    val dateFormat = java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.MEDIUM, java.text.DateFormat.SHORT,
        context.resources.configuration.locales[0])

    fun bind(accesses: List<UsageInsight.Access>, clear: () -> Unit) {
        sheet.title.setText(R.string.access_log_title)
        sheet.summary.isVisible = true
        sheet.summary.text = if (accesses.isEmpty()) "$label\n${context.getString(R.string.access_log_empty)}" else label
        sheet.action.isVisible = accesses.isNotEmpty()
        sheet.action.setText(R.string.activity_log_clear)
        sheet.action.setOnClickListener { clear() }
        sheet.action2.isVisible = true
        sheet.action2.setText(R.string.scopes_title)
        sheet.action2.setOnClickListener { showScopes(context, label, uid, packageName) }
        sheet.rows.removeAllViews()
        for (access in accesses) {
            val row = HomeRowBinding.inflate(inflater, sheet.rows, false)
            row.icon.isVisible = false
            row.title.text = when (access.name) {
                ServerConstants.ACCESS_SHELL -> context.getString(R.string.access_log_shell)
                ServerConstants.ACCESS_USER_SERVICE -> context.getString(R.string.access_log_user_service)
                // The name comes from the app.
                else -> if (access.name in SERVICE_NAMES) serviceLabel(context, access.name) else sanitizeLabel(access.name)
            }
            row.summary.isVisible = true
            row.summary.text = context.getString(R.string.access_log_entry, access.count, dateFormat.format(access.last))
            sheet.rows.addView(row.root, LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        }
    }

    val padding = (24 * context.resources.displayMetrics.density).toInt()
    val dialog = BottomSheetDialog(context).apply {
        setContentView(NestedScrollView(context).apply {
            setPadding(padding, padding, padding, padding)
            addView(sheet.root)
        })
    }

    // Off the main thread, so a hanging server can't freeze the app.
    fun load(clear: Boolean) {
        Thread {
            if (clear) runCatching { UsageInsight.clearAccessLog(uid) }
            // The binder call fails when the service died; the sheet is empty then.
            val accesses = runCatching { UsageInsight.accessLog(uid) }.getOrDefault(emptyList()).sortedByDescending { it.last }
            main.post {
                // The user may have closed the sheet meanwhile.
                if (!isShowing(context) || (clear && !dialog.isShowing)) return@post
                bind(accesses) { load(clear = true) }
                dialog.show()
            }
        }.start()
    }
    load(clear = false)
}
