package moe.shizuku.manager.home

import android.content.Context
import android.view.LayoutInflater
import android.view.View
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.core.widget.NestedScrollView
import moe.shizuku.manager.R
import moe.shizuku.manager.ShizukuSettings
import moe.shizuku.manager.app.AppAlertDialogBuilder
import moe.shizuku.manager.authorization.ScopeTemplate
import moe.shizuku.manager.authorization.ScopeTemplates
import moe.shizuku.manager.databinding.TemplateRowBinding

/**
 * The one place for the templates: which ones there are, which one new apps get, and the user's own to add,
 * change and delete. The built-in ones are fixed.
 */
fun showTemplates(context: Context) {
    val prefs = ShizukuSettings.getPreferences()
    val user = ScopeTemplates.user()
    // A template that is gone counts as none.
    val everything = ScopeTemplates.value(ScopeTemplates.BUILT_IN.first())
    val current = prefs.getString(ScopeTemplates.KEY_NEW_APPS, null)
        .takeIf { it != everything && ScopeTemplates.resolve(it, user) != null }.orEmpty()
    val pad = (8 * context.resources.displayMetrics.density).toInt()
    val reopen = { showTemplates(context) }
    lateinit var dialog: AlertDialog
    val radios = ArrayList<RadioButton>()
    val list = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(pad * 3, pad, pad * 3, 0)
        // Heads the column of the radio buttons.
        addView(TextView(context).apply {
            setText(R.string.settings_new_app_template)
            textAlignment = View.TEXT_ALIGNMENT_VIEW_END
        })
    }
    // [value] is what the setting for new apps stores for the row, [template] is set for one the user may change.
    fun row(title: String, scopes: Int, services: List<String>, value: String, template: ScopeTemplate? = null) {
        val row = TemplateRowBinding.inflate(LayoutInflater.from(context), list, true)
        row.title.text = title
        row.summary.text = scopesSummary(context, scopes, services)
        radios += row.newApps
        row.newApps.isChecked = value == current
        row.newApps.setOnClickListener { radio ->
            radios.forEach { it.isChecked = it === radio }
            prefs.edit().putString(ScopeTemplates.KEY_NEW_APPS, value).apply()
            // Only apps that get access from now on are new.
            if (value.isNotEmpty()) ScopeTemplates.markAllowedKnown()
        }
        if (template != null) row.texts.setOnClickListener {
            AppAlertDialogBuilder(context)
                .setTitle(title)
                .setItems(arrayOf(context.getString(R.string.scope_template_edit), context.getString(R.string.scope_template_delete))) { _, which ->
                    dialog.dismiss()
                    if (which == 0) editTemplate(context, template, reopen)
                    else AppAlertDialogBuilder(context)
                        .setTitle(R.string.scope_template_delete)
                        .setMessage(title)
                        // New apps no longer get a template that is gone.
                        .setPositiveButton(android.R.string.ok) { _, _ -> ScopeTemplates.delete(template) }
                        .setNegativeButton(android.R.string.cancel, null)
                        .setOnDismissListener { reopen() }
                        .show()
                }
                .setNegativeButton(android.R.string.cancel, null)
                .show()
        }
    }
    // Without a template a new app gets everything, so "Everything" stands for none.
    ScopeTemplates.BUILT_IN.forEach {
        row(context.getString(it.title), it.scopes, it.services, ScopeTemplates.value(it).takeIf { v -> v != everything }.orEmpty())
    }
    user.forEach { row(it.name, it.scopes, it.services, ScopeTemplates.value(it), it) }
    dialog = AppAlertDialogBuilder(context)
        .setTitle(R.string.apps_templates)
        .setView(NestedScrollView(context).apply { addView(list) })
        .setPositiveButton(R.string.scope_template_new) { _, _ -> editTemplate(context, null, reopen) }
        .setNegativeButton(R.string.about_dialog_button_close, null)
        .show()
}
