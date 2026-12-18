package moe.shizuku.manager.home

import android.app.Activity
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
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
import moe.shizuku.manager.R
import moe.shizuku.manager.app.AppAlertDialogBuilder
import moe.shizuku.manager.authorization.AppDetails
import moe.shizuku.manager.authorization.confirmGrant
import moe.shizuku.manager.authorization.readAppDetails
import moe.shizuku.manager.authorization.show
import moe.shizuku.manager.databinding.AppDetailsBinding
import moe.shizuku.manager.utils.UsageInsight
import moe.shizuku.server.IShizukuService
import rikka.core.content.asActivity
import rikka.shizuku.Shizuku
import rikka.shizuku.TsuyuConstants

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

private const val MAX_SERVICES = 32
private const val MAX_SERVICE_LENGTH = 200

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

/**
 * What to store for the services [checked] out of those [listed]: nothing (all services) when every listed one is
 * checked, null when more are checked than the server keeps.
 */
internal fun servicesToSave(checked: Collection<String>, listed: Collection<String>): List<String>? {
    val names = checked.map { it.trim() }.filter { it.isNotEmpty() && it.length <= MAX_SERVICE_LENGTH }.distinct()
    return when {
        listed.isNotEmpty() && names.containsAll(listed) -> emptyList()
        names.size > MAX_SERVICES -> null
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

/** The interfaces named in the output of `service list`, sorted. */
internal fun parseServiceList(output: String): List<String> =
    output.lines().mapNotNull { SERVICE_LINE.find(it.trim())?.groupValues?.get(1) }.distinct().sorted()

// Runs `service list` in the server, which may list and find every system service.
private fun readServices(): List<String> {
    val process = IShizukuService.Stub.asInterface(Shizuku.getBinder()).newProcess(arrayOf("service", "list"), null, null)
    return ParcelFileDescriptor.AutoCloseInputStream(process.inputStream).bufferedReader().use { parseServiceList(it.readText()) }
}

// Lazy, so that the unit tests can load this file without Android.
private val main by lazy { Handler(Looper.getMainLooper()) }

/**
 * Lets the user take parts of its access from an app, below where the app came from as in its request. Shows
 * nothing if the service does not answer. The server is asked off the main thread, so a hanging server can't
 * freeze the app.
 */
fun showScopes(context: Context, label: CharSequence, uid: Int, packageName: String, onSaved: () -> Unit = {}) {
    Thread {
        val (scopes, services) = runCatching { UsageInsight.scopes(uid) }.getOrNull() ?: return@Thread
        val appDetails = runCatching { readAppDetails(context, packageName, uid / 100000) }.getOrNull()
        main.post {
            val activity = runCatching { context.asActivity<Activity>() }.getOrNull()
            if (activity != null && !activity.isFinishing && !activity.isDestroyed)
                showScopes(context, label, uid, scopes, services, appDetails, onSaved)
        }
    }.start()
}

private fun showScopes(
    context: Context, label: CharSequence, uid: Int, scopes: Int, services: List<String>, appDetails: AppDetails?, onSaved: () -> Unit,
) {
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
    val details = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        isVisible = false
        addView(TextView(context).apply { setText(R.string.scopes_services_note) })
        addView(input)
        addView(search)
        addView(toggle, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            .apply { gravity = Gravity.END })
        addView(listScroll, LinearLayout.LayoutParams.MATCH_PARENT, metrics.heightPixels / 2)
    }
    val selected = services.toMutableSet()
    val listed = mutableListOf<String>()
    fun chosen(): Collection<String> = if (listed.isNotEmpty()) selected else input.text.lines()
    fun shown() = (0 until list.childCount).map { list.getChildAt(it) as CheckBox }.filter { it.isVisible }
    val summary = TextView(context).apply {
        minHeight = pad * 6
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
        gravity = Gravity.CENTER_VERTICAL
        val background = TypedValue()
        context.theme.resolveAttribute(android.R.attr.selectableItemBackground, background, true)
        setBackgroundResource(background.resourceId)
        TextViewCompat.setCompoundDrawableTintList(this, textColors)
    }
    fun update() {
        val save = servicesToSave(chosen(), listed)
        val count = save?.size ?: chosen().size
        summary.text = when {
            noServiceChecked(chosen(), listed) -> context.getString(R.string.scope_services_none)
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
    update()
    val section = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        isVisible = boxes[0].isChecked
        addView(summary)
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
            // Saved services that are not running now stay on top, checked.
            listed += (services + names).distinct()
            // No stored service means all of them, so the list starts with every one checked.
            selected.clear()
            selected += initiallyChecked(services, listed)
            listed.forEach { name ->
                list.addView(row(CheckBox(context)).apply {
                    text = name
                    isChecked = name in selected
                    setOnCheckedChangeListener { _, isChecked ->
                        if (isChecked) selected += name else selected -= name
                        update()
                    }
                })
            }
            update()
        }
    }.start()
    val content = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(pad * 2, pad, pad * 2, 0)
        if (appDetails != null) addView(AppDetailsBinding.inflate(LayoutInflater.from(context), this, false).also { it.show(appDetails) }.root)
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
    val dialog = AppAlertDialogBuilder(context)
        .setTitle(label)
        .setView(scroll)
        .setBackgroundInsetStart(pad)
        .setBackgroundInsetEnd(pad)
        .setBackgroundInsetTop(pad)
        .setBackgroundInsetBottom(pad)
        .setPositiveButton(android.R.string.ok, null)
        .setNegativeButton(android.R.string.cancel, null)
        .show()
    // Almost the whole screen, with the buttons at its bottom.
    dialog.window?.setLayout(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT)
    dialog.findViewById<android.view.View>(androidx.appcompat.R.id.parentPanel)?.layoutParams?.height =
        WindowManager.LayoutParams.MATCH_PARENT
    // Set here, so the dialog stays open when there are too many services.
    dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
        // The list is hidden without the system services scope: what is stored stays as it is.
        // With no service checked, the scope goes off instead.
        val noService = boxes[0].isChecked && noServiceChecked(chosen(), listed)
        val chosen = if (boxes[0].isChecked && !noService) servicesToSave(chosen(), listed) else services
        if (chosen == null) {
            Toast.makeText(context, context.getString(R.string.scope_services_too_many, MAX_SERVICES), Toast.LENGTH_LONG).show()
            return@setOnClickListener
        }
        val granted = SCOPES.filterIndexed { index, _ -> boxes[index].isChecked && !(index == 0 && noService) }.fold(0) { all, scope -> all or scope.first }
        val save = {
            Thread {
                // The server refuses what it can't store, and it may have stopped meanwhile.
                val saved = runCatching { UsageInsight.setScopes(uid, granted, chosen) }
                main.post {
                    saved.onSuccess { onSaved() }
                        .onFailure { Toast.makeText(context, R.string.scopes_not_saved, Toast.LENGTH_LONG).show() }
                }
            }.start()
        }
        if (widensAccess(scopes, services, granted, chosen)) context.confirmGrant(label.toString(), save) else save()
        dialog.dismiss()
    }
}
