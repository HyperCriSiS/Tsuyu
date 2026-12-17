package moe.shizuku.manager.home

import android.content.Context
import android.text.InputType
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import moe.shizuku.manager.R
import moe.shizuku.manager.app.AppAlertDialogBuilder
import moe.shizuku.manager.utils.UsageInsight
import rikka.shizuku.TsuyuConstants

private val SCOPES = listOf(
    TsuyuConstants.SCOPE_BINDER to R.string.scope_binder,
    TsuyuConstants.SCOPE_SHELL to R.string.access_log_shell,
    TsuyuConstants.SCOPE_USER_SERVICE to R.string.access_log_user_service,
    TsuyuConstants.SCOPE_PACKAGES to R.string.scope_packages,
    TsuyuConstants.SCOPE_APP_OPS to R.string.scope_app_ops,
    TsuyuConstants.SCOPE_PERMISSIONS to R.string.scope_permissions,
    TsuyuConstants.SCOPE_SETTINGS to R.string.scope_settings,
    TsuyuConstants.SCOPE_EVENT_PACKAGES to R.string.scope_event_packages,
    TsuyuConstants.SCOPE_EVENT_APP_OPS to R.string.scope_event_app_ops,
)

private const val MAX_SERVICES = 32
private const val MAX_SERVICE_LENGTH = 200

/** The interfaces of system services typed into the dialog, one per line. */
internal fun parseServices(text: String): List<String> =
    text.lines().map { it.trim() }.filter { it.isNotEmpty() && it.length <= MAX_SERVICE_LENGTH }.distinct().take(MAX_SERVICES)

/** Lets the user take parts of its access from an app. Shows nothing if the service does not answer. */
fun showScopes(context: Context, label: CharSequence, uid: Int) {
    val (scopes, services) = runCatching { UsageInsight.scopes(uid) }.getOrNull() ?: return
    val checked = BooleanArray(SCOPES.size) { scopes and SCOPES[it].first != 0 }
    val pad = (24 * context.resources.displayMetrics.density).toInt()
    val input = EditText(context).apply {
        setHint(R.string.scope_services_hint)
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        setText(services.joinToString("\n"))
    }
    AppAlertDialogBuilder(context)
        .setTitle(label)
        .setMultiChoiceItems(SCOPES.map { context.getString(it.second) }.toTypedArray(), checked) { _, which, isChecked ->
            checked[which] = isChecked
        }
        .setView(LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad / 2, pad, 0)
            addView(TextView(context).apply { setText(R.string.scopes_note) })
            addView(input)
            addView(TextView(context).apply { setText(R.string.scopes_services_note) })
        })
        .setPositiveButton(android.R.string.ok) { _, _ ->
            val chosen = SCOPES.filterIndexed { index, _ -> checked[index] }.fold(0) { all, scope -> all or scope.first }
            // The server refuses what it can't store, and it may have stopped meanwhile.
            runCatching { UsageInsight.setScopes(uid, chosen, parseServices(input.text.toString())) }
                .onFailure { Toast.makeText(context, R.string.scopes_not_saved, Toast.LENGTH_LONG).show() }
        }
        .setNegativeButton(android.R.string.cancel, null)
        .show()
}
