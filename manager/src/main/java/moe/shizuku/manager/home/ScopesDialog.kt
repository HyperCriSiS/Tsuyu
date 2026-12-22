package moe.shizuku.manager.home

import android.app.Activity
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.text.InputFilter
import android.text.InputType
import android.util.TypedValue
import android.view.Gravity
import android.view.LayoutInflater
import android.view.WindowManager
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.core.view.isVisible
import androidx.core.widget.NestedScrollView
import androidx.core.widget.TextViewCompat
import androidx.core.widget.doAfterTextChanged
import com.google.android.material.button.MaterialButton
import com.google.android.material.color.MaterialColors
import moe.shizuku.manager.R
import moe.shizuku.manager.app.AppAlertDialogBuilder
import moe.shizuku.manager.authorization.AppDetails
import moe.shizuku.manager.authorization.AuthorizationManager
import moe.shizuku.manager.authorization.ScopeTemplate
import moe.shizuku.manager.authorization.ScopeTemplates
import moe.shizuku.manager.authorization.confirmGrant
import moe.shizuku.manager.authorization.readAppDetails
import moe.shizuku.manager.authorization.show
import moe.shizuku.manager.databinding.AppDetailsBinding
import moe.shizuku.manager.utils.ServerShell
import moe.shizuku.manager.utils.UsageInsight
import rikka.core.content.asActivity
import rikka.shizuku.Shizuku
import rikka.shizuku.TsuyuConstants
import rikka.shizuku.server.Scopes

private val SCOPES = listOf(
    TsuyuConstants.SCOPE_BINDER to R.string.scope_binder,
    TsuyuConstants.SCOPE_SHELL to R.string.access_log_shell,
    TsuyuConstants.SCOPE_USER_SERVICE to R.string.access_log_user_service,
    TsuyuConstants.SCOPE_PACKAGES to R.string.scope_packages,
    TsuyuConstants.SCOPE_INSTALL to R.string.scope_install,
    TsuyuConstants.SCOPE_APP_DATA to R.string.scope_app_data,
    TsuyuConstants.SCOPE_APP_OPS to R.string.scope_app_ops,
    TsuyuConstants.SCOPE_PERMISSIONS to R.string.scope_permissions,
    TsuyuConstants.SCOPE_SETTINGS to R.string.scope_settings,
    TsuyuConstants.SCOPE_EVENT_PACKAGES to R.string.scope_event_packages,
    TsuyuConstants.SCOPE_EVENT_APP_OPS to R.string.scope_event_app_ops,
)

// A line of `service list`: "12\tpackage: [android.content.pm.IPackageManager]".
private val SERVICE_LINE = Regex("""^\d+\s+\S+: \[(.+)]$""")

/** How many of the scopes in [scopes] are allowed, and how many there are. */
internal fun scopeCount(scopes: Int) = SCOPES.count { scopes and it.first != 0 } to SCOPES.size

/** What the home list shows for an app with access: all of it, or how many scopes are left. */
fun scopesSummary(context: Context, scopes: Int, services: List<String>): String {
    val (allowed, total) = scopeCount(scopes)
    return if (allowed == total && services.isEmpty()) context.getString(R.string.home_apps_allowed_all)
    else context.getString(R.string.home_apps_allowed_scopes, allowed, total)
}

/** What the templates dialog shows for a template: all scopes, or how many of them. */
fun templateSummary(context: Context, scopes: Int, services: List<String>): String {
    val (allowed, total) = scopeCount(scopes)
    return if (allowed == total && services.isEmpty()) context.getString(R.string.scope_template_all)
    else context.getString(R.string.scope_template_scopes, allowed, total)
}

/**
 * What to store for the services [checked] out of those [listed]: nothing (all services) when every listed one is
 * checked, null when more are checked than the server keeps.
 */
internal fun servicesToSave(checked: Collection<String>, listed: Collection<String>): List<String>? {
    val names = checked.map { it.trim() }.filter { it.isNotEmpty() && it.length <= Scopes.MAX_SERVICE_LENGTH }.distinct()
    return when {
        listed.isNotEmpty() && names.containsAll(listed) -> emptyList()
        names.size > Scopes.MAX_SERVICES -> null
        else -> names
    }
}

/** The services checked when the list appears: all of them for an app that may use every service, else the stored ones. */
internal fun initiallyChecked(stored: Collection<String>, listed: Collection<String>): Set<String> =
    if (stored.isEmpty()) listed.toSet() else stored.toSet()

/**
 * Whether none of the [listed] services is checked. "Select none" means no service, while an empty list stores all of
 * them, so saving then turns the system services scope off.
 */
internal fun noServiceChecked(checked: Collection<String>, listed: Collection<String>) =
    listed.isNotEmpty() && checked.none { it.isNotBlank() }

/**
 * Whether a change gives an app more than it has: a scope, or a system service it could not call. No named
 * service means all of them. Giving more is a grant and is confirmed like one.
 */
internal fun widensAccess(scopes: Int, services: Collection<String>, newScopes: Int, newServices: Collection<String>) =
    newScopes and scopes.inv() != 0 || (services.isNotEmpty() && (newServices.isEmpty() || !services.containsAll(newServices)))

/** An app with access and what it may do now, null if that could not be read. */
internal class ScopedApp(val label: String, val packageName: String, val uid: Int, val access: Pair<Int, List<String>>?)

/** Those of [apps], each with what it may do now, that get more when [scopes] and [services] are written to all of them. */
internal fun <T> widened(apps: List<Pair<T, Pair<Int, List<String>>?>>, scopes: Int, services: Collection<String>): List<T> =
    apps.filter { (_, now) -> now == null || widensAccess(now.first, now.second, scopes, services) }.map { it.first }

/** How many of the writes worked, and the [labels] of the apps whose write failed. */
internal fun applyResult(labels: List<String>, saved: List<Boolean>) =
    saved.count { it } to labels.filterIndexed { index, _ -> !saved[index] }

/** The interfaces named in the output of `service list`, sorted. */
internal fun parseServiceList(output: String): List<String> =
    output.lines().mapNotNull { SERVICE_LINE.find(it.trim())?.groupValues?.get(1) }.distinct().sorted()

/** What apps get from a service instead of by name, so `service list` does not know it. The server checks it all the same. */
private val HANDED_OUT = listOf(
    "android.content.IContentProvider",
    "android.content.pm.IPackageInstaller",
    "android.content.pm.IPackageInstallerSession",
)

// Runs `service list` in the server, which may list and find every system service.
private fun readServices(): List<String> =
    parseServiceList(ServerShell.run("service", "list")!!).let { if (it.isEmpty()) it else (it + HANDED_OUT).distinct().sorted() }

// Lazy, so that the unit tests can load this file without Android.
internal val main by lazy { Handler(Looper.getMainLooper()) }

/**
 * Lets the user take parts of its access from an app, below where the app came from as in its request. Shows
 * nothing if the service does not answer. The server is asked off the main thread, so a hanging server can't
 * freeze the app.
 */
fun showScopes(context: Context, label: CharSequence, uid: Int, packageName: String, onSaved: () -> Unit = {}) {
    Thread {
        val (scopes, services) = runCatching { UsageInsight.scopes(uid) }.getOrNull() ?: return@Thread
        val appDetails = runCatching { readAppDetails(context, packageName, uid / 100000) }.getOrNull()
        main.post { if (isShowing(context)) showScopes(context, label, uid, packageName, scopes, services, appDetails, onSaved) }
    }.start()
}

internal fun isShowing(context: Context) =
    runCatching { context.asActivity<Activity>() }.getOrNull()?.let { !it.isFinishing && !it.isDestroyed } == true

/** The scope checkboxes and the services picker in their scrolling [view], as the dialog of an app and the template editor show them. */
private class ScopesEditor(
    val view: NestedScrollView,
    /** Null, with a note, when more services are chosen than the server keeps. */
    val choice: () -> Pair<Int, List<String>>?,
    /** Sets the boxes. Nothing is stored before the user saves. */
    val show: (Int, List<String>) -> Unit,
)

/** Builds the editor for [scopes] and [services]. [header] adds what stands above the checkboxes. */
private fun scopesEditor(context: Context, scopes: Int, services: List<String>, header: LinearLayout.() -> Unit): ScopesEditor {
    val metrics = context.resources.displayMetrics
    val pad = (8 * metrics.density).toInt()
    fun row(box: CheckBox) = box.apply {
        minimumHeight = pad * 6
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
    }
    val boxes = SCOPES.map { (scope, name) -> row(CheckBox(context)).apply { setText(name); isChecked = scopes and scope != 0 } }
    // Used only if the list of services can't be read.
    val input = EditText(context).apply {
        setHint(R.string.scope_services_hint)
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        setText(services.joinToString("\n"))
        isVisible = false
    }
    val search = EditText(context).apply {
        setHint(R.string.scope_services_search)
        isSingleLine = true
        isVisible = false
    }
    val list = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
    // Applies to the services the search shows.
    val toggle = MaterialButton(context, null, androidx.appcompat.R.attr.borderlessButtonStyle).apply { isVisible = false }
    // The list scrolls on its own inside the scrolling dialog, so a long list keeps the scopes in reach.
    val listScroll = NestedScrollView(context).apply {
        isVisible = false
        addView(list)
    }
    val note = TextView(context).apply { setText(R.string.scopes_services_note) }
    val noteColors = note.textColors
    // With these an app gets around a limit on the services.
    val bypass = boxes.filterIndexed { index, _ ->
        SCOPES[index].first and (TsuyuConstants.SCOPE_SHELL or TsuyuConstants.SCOPE_USER_SERVICE) != 0
    }
    val details = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        isVisible = false
        addView(input)
        addView(search)
        addView(toggle, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            .apply { gravity = Gravity.END })
        addView(listScroll, LinearLayout.LayoutParams.MATCH_PARENT, metrics.heightPixels / 2)
    }
    // What the list of services starts from: the services of the app, or of the template that was picked.
    var stored = services
    val selected = services.toMutableSet()
    val listed = mutableListOf<String>()
    fun chosen(): Collection<String> = if (listed.isNotEmpty()) selected else input.text.lines()
    fun shown() = (0 until list.childCount).map { list.getChildAt(it) as CheckBox }.filter { it.isVisible }
    lateinit var update: () -> Unit
    fun addService(name: String) = list.addView(row(CheckBox(context)).apply {
        text = serviceLabel(context, name)
        tag = name
        isChecked = name in selected
        setOnCheckedChangeListener { _, isChecked ->
            if (isChecked) selected += name else selected -= name
            update()
        }
    })
    val summary = TextView(context).apply {
        minHeight = pad * 6
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
        gravity = Gravity.CENTER_VERTICAL
        val background = TypedValue()
        context.theme.resolveAttribute(android.R.attr.selectableItemBackground, background, true)
        setBackgroundResource(background.resourceId)
        TextViewCompat.setCompoundDrawableTintList(this, textColors)
    }
    update = {
        val save = servicesToSave(chosen(), listed)
        val count = save?.size ?: chosen().size
        val none = noServiceChecked(chosen(), listed)
        // Stands out, also above a closed list, while the limit the user set can be bypassed.
        val bypassed = !none && count > 0 && bypass.any { it.isChecked }
        note.isVisible = details.isVisible || bypassed
        if (bypassed) note.setTextColor(MaterialColors.getColor(note, androidx.appcompat.R.attr.colorError))
        else note.setTextColor(noteColors)
        summary.text = when {
            none -> context.getString(R.string.scope_services_none)
            count == 0 -> context.getString(R.string.scope_services_all)
            else -> context.getString(R.string.scope_services_count, count)
        }
        summary.setCompoundDrawablesRelativeWithIntrinsicBounds(0, 0,
            if (details.isVisible) R.drawable.ic_arrow_drop_up_24 else R.drawable.ic_arrow_drop_down_24, 0)
        val boxesShown = shown()
        toggle.setText(if (boxesShown.isNotEmpty() && boxesShown.all { it.isChecked }) R.string.scope_services_select_none
            else R.string.scope_services_select_all)
    }
    toggle.setOnClickListener {
        val boxesShown = shown()
        val check = !boxesShown.all { it.isChecked }
        boxesShown.forEach { it.isChecked = check }
    }
    summary.setOnClickListener { details.isVisible = !details.isVisible; update() }
    input.doAfterTextChanged { update() }
    search.doAfterTextChanged { query ->
        for (i in 0 until list.childCount) {
            val box = list.getChildAt(i) as CheckBox
            box.isVisible = box.text.contains(query.toString().trim(), ignoreCase = true)
        }
        update()
    }
    bypass.forEach { it.setOnCheckedChangeListener { _, _ -> update() } }
    update()
    val section = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        isVisible = boxes[0].isChecked
        addView(summary)
        addView(note)
        addView(details)
    }
    boxes[0].setOnCheckedChangeListener { _, isChecked -> section.isVisible = isChecked }
    Thread {
        val names = runCatching { readServices() }.getOrNull()?.takeIf { it.isNotEmpty() }
        list.post {
            if (names == null) {
                input.isVisible = true
                return@post
            }
            search.isVisible = true
            toggle.isVisible = true
            listScroll.isVisible = true
            // Those with a plain name come first, then saved services that are not running now, checked.
            listed += (stored + names).distinct().sortedBy { it !in SERVICE_NAMES }
            // No stored service means all of them, so the list starts with every one checked.
            selected.clear()
            selected += initiallyChecked(stored, listed)
            listed.forEach(::addService)
            update()
        }
    }.start()
    // Null, with a note, when more services are chosen than the server keeps.
    fun choice(): Pair<Int, List<String>>? {
        // The list is hidden without the system services scope: what is stored stays as it is.
        // With no service checked, the scope goes off instead.
        val noService = boxes[0].isChecked && noServiceChecked(chosen(), listed)
        val chosen = if (boxes[0].isChecked && !noService) servicesToSave(chosen(), listed) else stored
        if (chosen == null) {
            Toast.makeText(context, context.getString(R.string.scope_services_too_many, Scopes.MAX_SERVICES), Toast.LENGTH_LONG).show()
            return null
        }
        return SCOPES.filterIndexed { index, _ -> boxes[index].isChecked && !(index == 0 && noService) }
            .fold(0) { all, scope -> all or scope.first } to chosen
    }
    // Sets the boxes. Nothing is stored before the user saves.
    fun showTemplate(scopes: Int, names: List<String>) {
        stored = names
        SCOPES.forEachIndexed { index, scope -> boxes[index].isChecked = scopes and scope.first != 0 }
        input.setText(names.joinToString("\n"))
        if (listed.isNotEmpty()) {
            names.filter { it !in listed }.forEach { listed += it; addService(it) }
            val checked = initiallyChecked(names, listed)
            for (i in 0 until list.childCount) (list.getChildAt(i) as CheckBox).let { it.isChecked = it.tag in checked }
        }
        update()
    }
    val content = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(pad * 2, pad, pad * 2, 0)
        header()
        boxes.forEachIndexed { index, box ->
            addView(box)
            if (index == 0) addView(section)
        }
        addView(TextView(context).apply { setText(R.string.scopes_note) })
    }
    val scroll = NestedScrollView(context).apply { addView(content) }
    // Scrolled to the services, their search and list fill what the dialog shows.
    scroll.addOnLayoutChangeListener { _, _, top, _, bottom, _, _, _, _ ->
        val height = bottom - top - search.height - toggle.height
        if (height > 0 && listScroll.layoutParams.height != height) scroll.post {
            listScroll.layoutParams.height = height
            listScroll.requestLayout()
        }
    }
    return ScopesEditor(scroll, ::choice, ::showTemplate)
}

/**
 * Shows [editor] on almost the whole screen. [onOk] gets the choice and tells whether the dialog may close.
 * With [onDelete] there is a button to delete the template, which leaves the dialog open.
 */
private fun showEditor(
    context: Context, title: CharSequence, editor: ScopesEditor, onDelete: ((AlertDialog) -> Unit)? = null,
    onOk: (Int, List<String>) -> Boolean,
): AlertDialog {
    val pad = (8 * context.resources.displayMetrics.density).toInt()
    val dialog = AppAlertDialogBuilder(context)
        .setTitle(title)
        .setView(editor.view)
        .setBackgroundInsetStart(pad)
        .setBackgroundInsetEnd(pad)
        .setBackgroundInsetTop(pad)
        .setBackgroundInsetBottom(pad)
        .setPositiveButton(android.R.string.ok, null)
        .setNegativeButton(android.R.string.cancel, null)
        .apply { if (onDelete != null) setNeutralButton(R.string.scope_template_delete, null) }
        .show()
    // With the buttons at its bottom.
    dialog.window?.setLayout(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT)
    dialog.findViewById<android.view.View>(androidx.appcompat.R.id.parentPanel)?.layoutParams?.height =
        WindowManager.LayoutParams.MATCH_PARENT
    // Set here, so the dialog stays open when there are too many services.
    dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
        val (granted, chosen) = editor.choice() ?: return@setOnClickListener
        if (onOk(granted, chosen)) dialog.dismiss()
    }
    dialog.getButton(AlertDialog.BUTTON_NEUTRAL)?.setOnClickListener { onDelete?.invoke(dialog) }
    return dialog
}

/** Lets the user pick one of the templates, the built-in ones first. */
private fun pickTemplate(context: Context, title: Int, onPicked: (Int, List<String>) -> Unit) {
    val all = ScopeTemplates.BUILT_IN.map { Triple(context.getString(it.title), it.scopes, it.services) } +
        ScopeTemplates.user().map { Triple(it.name, it.scopes, it.services) }
    AppAlertDialogBuilder(context)
        .setTitle(title)
        .setItems(all.map { it.first }.toTypedArray()) { _, which -> onPicked(all[which].second, all[which].third) }
        .setNegativeButton(android.R.string.cancel, null)
        .show()
}

/** Writes [scopes] and [services] to [apps]. Giving any of them more is confirmed once, under [title]. */
private fun applyScopes(context: Context, title: String, apps: List<ScopedApp>, scopes: Int, services: List<String>, onSaved: () -> Unit) {
    val write = {
        Thread {
            // The server refuses what it can't store, and it may have stopped meanwhile.
            val saved = apps.map { runCatching { UsageInsight.setScopes(it.uid, scopes, services) }.isSuccess }
            main.post {
                // The user chose these scopes: the template for new apps must not replace them.
                ScopeTemplates.markKnown(apps.filterIndexed { index, _ -> saved[index] }.map { ScopeTemplates.knownKey(it.packageName, it.uid) })
                val (count, failed) = applyResult(apps.map { it.label }, saved)
                if (count > 0) onSaved()
                if (failed.isNotEmpty()) Toast.makeText(context, if (apps.size == 1) context.getString(R.string.scopes_not_saved)
                    else context.getString(R.string.scopes_apply_result, count, failed.joinToString()), Toast.LENGTH_LONG).show()
            }
        }.start()
    }
    if (widened(apps.map { it to it.access }, scopes, services).isEmpty()) write() else context.confirmGrant(title, write)
}

/**
 * Lets the user pick a template and writes it to [apps], each given as label, package and UID. An app without
 * access keeps the scopes for when it is allowed.
 */
fun applyTemplate(context: Context, apps: List<Triple<String, String, Int>>, onSaved: () -> Unit) {
    pickTemplate(context, R.string.apps_apply_template) { scopes, services ->
        Thread {
            val scoped = apps.map { (label, packageName, uid) ->
                ScopedApp(label, packageName, uid, runCatching { UsageInsight.scopes(uid) }.getOrNull())
            }
            main.post {
                if (isShowing(context)) applyScopes(context, context.getString(R.string.apps_apply_template), scoped, scopes, services, onSaved)
            }
        }.start()
    }
}

private fun showScopes(
    context: Context, label: CharSequence, uid: Int, packageName: String, scopes: Int, services: List<String>, appDetails: AppDetails?,
    onSaved: () -> Unit,
) {
    val load = MaterialButton(context, null, androidx.appcompat.R.attr.borderlessButtonStyle).apply { setText(R.string.scope_template_load) }
    val editor = scopesEditor(context, scopes, services) {
        if (appDetails != null) addView(AppDetailsBinding.inflate(LayoutInflater.from(context), this, false).also { it.show(appDetails) }.root)
        addView(load, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT))
    }
    load.setOnClickListener { pickTemplate(context, R.string.scope_template_load, editor.show) }
    showEditor(context, label, editor) { granted, chosen ->
        applyScopes(context, label.toString(), listOf(ScopedApp(label.toString(), packageName, uid, scopes to services)), granted, chosen, onSaved)
        true
    }
}

/** The editor of a template of the user: [old] to change, or a new one that starts with everything. [onDone] runs when it closes. */
internal fun editTemplate(context: Context, old: ScopeTemplate?, onDone: () -> Unit) {
    val name = EditText(context).apply {
        setHint(R.string.scope_template_name)
        isSingleLine = true
        filters = arrayOf(InputFilter.LengthFilter(ScopeTemplates.MAX_NAME))
        setText(old?.name)
    }
    val editor = scopesEditor(context, old?.scopes ?: Scopes.ALL, old?.services.orEmpty()) { addView(name) }
    // Asks first. Canceled, the editor is still there with what was typed.
    val delete = { dialog: AlertDialog ->
        AppAlertDialogBuilder(context)
            .setTitle(R.string.scope_template_delete)
            .setMessage(old!!.name)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                // New apps no longer get a template that is gone, but everything.
                if (ScopeTemplates.delete(old)) Toast.makeText(context, context.getString(R.string.settings_new_app_template) + ": " +
                    context.getString(R.string.scope_template_everything), Toast.LENGTH_LONG).show()
                dialog.dismiss()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
        Unit
    }
    showEditor(context, old?.name ?: context.getString(R.string.scope_template_new), editor, delete.takeIf { old != null }) { scopes, services ->
        val typed = ScopeTemplates.cleanName(name.text.toString())
        // Saving over another template would replace it without a word.
        val error = when {
            typed.isEmpty() -> R.string.scope_template_name_missing
            ScopeTemplates.nameTaken(ScopeTemplates.user(), old?.name, typed, ScopeTemplates.BUILT_IN.map { context.getString(it.title) }) -> R.string.scope_template_name_taken
            else -> null
        }
        if (error != null) {
            name.error = context.getString(error)
            name.requestFocus()
        } else ScopeTemplates.store(old?.name, ScopeTemplate(typed, scopes, services))
        error == null
    }.setOnDismissListener { onDone() }
}
