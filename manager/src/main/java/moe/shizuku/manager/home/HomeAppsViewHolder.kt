package moe.shizuku.manager.home

import moe.shizuku.manager.app.AppAlertDialogBuilder
import android.os.Build
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.widget.PopupMenu
import androidx.core.view.isVisible
import com.google.android.material.color.MaterialColors
import com.google.android.material.snackbar.Snackbar
import moe.shizuku.manager.R
import moe.shizuku.manager.utils.refuseCoveredTaps
import moe.shizuku.manager.ShizukuSettings
import moe.shizuku.manager.app.SnackbarHelper
import moe.shizuku.manager.authorization.AuthorizationManager
import moe.shizuku.manager.authorization.ScopeTemplates
import moe.shizuku.manager.authorization.adbLimitedDialog
import moe.shizuku.manager.authorization.confirmGrant
import moe.shizuku.manager.authorization.labelWithUser
import moe.shizuku.manager.authorization.sanitizeLabel
import moe.shizuku.manager.databinding.HomeAppRowBinding
import moe.shizuku.manager.databinding.HomeItemContainerBinding
import moe.shizuku.manager.databinding.HomeSectionBinding
import moe.shizuku.manager.management.AppEntry
import moe.shizuku.manager.management.AppsFilterBar
import moe.shizuku.manager.utils.ActivityLog
import moe.shizuku.manager.utils.AppIconCache
import moe.shizuku.manager.utils.ShizukuSystemApis
import moe.shizuku.manager.utils.UsageInsight
import moe.shizuku.manager.utils.UserHandleCompat
import rikka.core.content.asActivity
import rikka.recyclerview.BaseViewHolder
import rikka.shizuku.Shizuku
import java.io.File
import java.util.Locale
import rikka.recyclerview.BaseViewHolder.Creator

/** How "Pause all" remembers an app. A reinstalled app has another UID, or no entry in the server, and is not turned on again. */
internal fun pausedEntry(packageName: String, uid: Int) = "$packageName:$uid"

/** Labels (with their package) that tell every row apart: apps of the same name also show their package. */
internal fun distinctLabels(apps: List<Pair<String, String>>) = apps.map { (label, packageName) ->
    if (apps.count { it.first == label } > 1) "$label ($packageName)" else label
}

/** The bulk buttons act on every app. While a search hides some of them, the label says how many that is. */
internal fun bulkLabel(label: String, total: Int, shown: Int, locale: Locale) =
    if (shown < total) String.format(locale, "%s (%d)", label, total) else label

/** The apps that use Tsuyu, with a switch each, right on the status tab. */
class HomeAppsViewHolder(
    private val binding: HomeSectionBinding,
    root: View,
    private val onChanged: () -> Unit,
) : BaseViewHolder<List<PackageInfo>>(root) {

    companion object {
        fun creator(onChanged: () -> Unit) = Creator<List<PackageInfo>> { inflater: LayoutInflater, parent: ViewGroup? ->
            val outer = HomeItemContainerBinding.inflate(inflater, parent, false)
            val inner = HomeSectionBinding.inflate(inflater, outer.root, true)
            outer.fitSection()
            outer.root.isClickable = false
            outer.root.isFocusable = false
            HomeAppsViewHolder(inner, outer.root, onChanged)
        }
    }

    private val filterBar = AppsFilterBar.attach(binding, ::bindRows)
    private val chips get() = filterBar.binding

    /** Whether the rows are picked for one action on several apps. A long press on a row starts it. */
    private var selecting = false

    /** The rows picked while [selecting], by [entry]. With none left the selection ends. */
    private val selected = HashSet<String>()

    private fun activity() = runCatching { itemView.context.asActivity<ComponentActivity>() }.getOrNull()

    private val leaveSelection = object : OnBackPressedCallback(true) {
        override fun handleOnBackPressed() {
            // On another tab nobody sees the selection, so the back key also does what it does without one.
            val seen = itemView.isShown
            endSelection()
            if (!seen) activity()?.onBackPressedDispatcher?.onBackPressed()
        }
    }

    private fun endSelection() {
        if (!selecting) return
        selected.clear()
        onBind()
    }

    init {
        chips.templates.setOnClickListener { showTemplates(itemView.context) }
        // The toolbar has such a button as well.
        chips.more.contentDescription = itemView.context.getString(R.string.tab_apps) + ": " + chips.more.contentDescription
        // Scrolled off screen, the back key must not be taken for a selection nobody sees.
        itemView.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) {}
            override fun onViewDetachedFromWindow(v: View) = endSelection()
        })
    }

    private fun lastState(pi: PackageInfo) = AuthorizationManager.lastState(pi.packageName, pi.applicationInfo!!.uid)

    // Binder calls fail when the service dies while the list is shown; the card hides on the next reload.
    /** Null when the read failed: then nothing is known, which is not the same as off. Only inside [AuthorizationManager.change]. */
    private fun state(pi: PackageInfo) =
        runCatching { AuthorizationManager.state(pi.packageName, pi.applicationInfo!!.uid) }.getOrNull()

    /** Built once per bind: labels and grants cost a call each, typing only filters. */
    private var entries: List<Pair<PackageInfo, AppEntry>> = emptyList()

    /** The apps whose own change is on its way, by [entry]. Until the server has answered, another tap on them changes nothing. */
    private val changing = HashSet<String>()

    /** What the rows show, by [entry]. The buttons act on this and not on a new read. */
    private val states = HashMap<String, AuthorizationManager.GrantState?>()

    /** The scopes of the apps with access, by UID, read off the main thread after each bind. */
    private val scopes = HashMap<Int, Pair<Int, List<String>>>()
    private var scopesRead = 0

    private fun entry(pi: PackageInfo) = pausedEntry(pi.packageName, pi.applicationInfo!!.uid)

    /** The label of the app, with the profile if it is not the one of this user. */
    private fun label(pi: PackageInfo): String {
        val ai = pi.applicationInfo!!
        val label = sanitizeLabel(ai.loadLabel(itemView.context.packageManager)).ifEmpty { pi.packageName }
        return labelWithUser(label, ai.uid)
    }

    /** The apps that "Pause all" turned off, so that "Resume" turns exactly these back on. */
    private var paused: Set<String>
        get() = ShizukuSettings.getPreferences().getStringSet("paused_apps", emptySet())!!
        set(value) = ShizukuSettings.getPreferences().edit().putStringSet("paused_apps", value).apply()

    /**
     * Changes the access and reads it again. Only inside [AuthorizationManager.change].
     *
     * @param configOnly grant without the runtime permission
     * @param onLimited adb may not grant the runtime permission here
     */
    private fun setGranted(pi: PackageInfo, on: Boolean, log: Boolean = true, configOnly: Boolean = false,
                           onLimited: () -> Unit = {}): AuthorizationManager.GrantState? {
        val ai = pi.applicationInfo!!
        val label = ai.loadLabel(itemView.context.packageManager).toString()
        try {
            if (on) {
                // "Resume" turns back on what was on. Any other grant is a new one and gets the template for new apps.
                try {
                    AuthorizationManager.grant(pi.packageName, ai.uid, configOnly, template = log)
                } catch (e: SecurityException) {
                    // adb may not grant the permission here. "Resume" only returns what the user had allowed.
                    if (log) throw e
                    AuthorizationManager.grant(pi.packageName, ai.uid, configOnly = true)
                }
                if (log) ActivityLog.add(ActivityLog.Event.ACCESS_GRANTED, label)
                // Turned on by hand while paused: no longer waiting for "Resume".
                paused.let { if (entry(pi) in it) paused = it - entry(pi) }
            } else {
                AuthorizationManager.revoke(pi.packageName, ai.uid)
                if (log) ActivityLog.add(ActivityLog.Event.ACCESS_REVOKED, label)
            }
        } catch (e: AuthorizationManager.TemplateNotAppliedException) {
            showToast(itemView.context.getString(R.string.scopes_not_saved))
        } catch (e: Exception) {
            // adb without the needed permission (the card above explains this), or the service died.
            if (on && e is SecurityException && runCatching { Shizuku.getUid() }.getOrDefault(0) != 0) onLimited()
        }
        return state(pi)
    }

    private fun showToast(text: String) = main.post { Toast.makeText(itemView.context, text, Toast.LENGTH_LONG).show() }

    /** Changes several apps, as the rows show them. So not while a change is on its way that they do not show yet. */
    private fun changeAll(done: () -> Unit = {}, work: () -> Unit) {
        if (AuthorizationManager.pendingChanges == 0) AuthorizationManager.change(work) {
            done()
            onChanged()
        }
    }

    override fun onBind() {
        val context = itemView.context
        val apps = data
        states.clear()
        apps.forEach { states[entry(it)] = lastState(it) }
        fun isOn(pi: PackageInfo) = states[entry(pi)]?.on == true
        // An app that has access is not new: the template for new apps never changes it.
        ScopeTemplates.markKnown(apps.filter(::isOn).map { ScopeTemplates.knownKey(it.packageName, it.applicationInfo!!.uid) })
        entries = distinctLabels(apps.map { label(it) to it.packageName })
            .mapIndexed { i, label -> apps[i] to AppEntry(apps[i].packageName, label, isOn(apps[i]), uid = apps[i].applicationInfo!!.uid,
                lastUsed = UsageInsight.lastUse(apps[i].applicationInfo!!.uid)) }
        val count = entries.count { it.second.granted }
        // Once ever, as soon as an app has access: a snackbar needs the row to be on screen.
        if (count > 0) itemView.post {
            if (itemView.isAttachedToWindow && ShizukuSettings.takeScopesHint())
                // With the access log on, the tap opens the log, which leads to the scopes.
                SnackbarHelper.show(context, itemView, context.getString(R.string.home_apps_scopes_hint), Snackbar.LENGTH_LONG)
        }
        val pausedApps = paused
        filterBar.show(apps.size)
        filterBar.summary = when {
            apps.isEmpty() -> context.getString(R.string.home_apps_empty)
            pausedApps.isEmpty() -> context.getString(R.string.home_apps_summary, count, apps.size)
            else -> context.getString(R.string.home_apps_paused) + "\n" + context.getString(R.string.home_apps_summary, count, apps.size)
        }

        val allGranted = count == apps.size
        val actionLabel = if (allGranted) R.string.home_apps_revoke_all else R.string.home_apps_allow_all
        val switchAll: () -> Unit = {
            val change: () -> Unit = {
                // An app with a timed grant shows as on and is skipped: "Turn all on" must not make it permanent.
                val others = apps.filter { isOn(it) == allGranted }
                changeAll { others.forEach { setGranted(it, !allGranted) } }
            }
            val grant: () -> Unit = { context.confirmGrant(context.getString(actionLabel), change) }
            if (allGranted) change()
            // The entries of the menu can not refuse a tap that goes through the window of another app. This dialog does.
            else if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) AppAlertDialogBuilder(context)
                .setMessage(actionLabel)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(android.R.string.ok) { _, _ -> grant() }
                .show()
            else grant()
        }

        val pause = {
            // A failed read is not "off": such an app is turned off as well.
            val on = entries.filter { states[entry(it.first)]?.on != false }
            // A timed grant just ends: "Resume" would turn it into a permanent one.
            val lasting = on.map { it.first }.filter { states[entry(it)]?.granted == true }
            changeAll {
                // Before the first one: this process may end in between, and "Resume" has to know them.
                paused = lasting.map { entry(it) }.toSet()
                val after = on.associate { it.first to setGranted(it.first, false, log = false) }
                // Keep only what was really turned off, for adb without the needed permission.
                paused = lasting.filter { after[it]?.granted == false }.map { entry(it) }.toSet()
                val left = on.filter { after[it.first]?.on != false }
                if (left.isEmpty()) ActivityLog.add(ActivityLog.Event.APPS_PAUSED)
                else {
                    // Not "all apps paused": the log names what was turned off, the user sees what was not.
                    (on - left).forEach { ActivityLog.add(ActivityLog.Event.ACCESS_REVOKED, it.second.label) }
                    showToast(context.getString(R.string.home_apps_still_allowed, left.joinToString { it.second.label }))
                }
            }
        }

        for (chip in listOf(chips.more, chips.action, chips.action2, chips.action3, chips.templates)) chip.refuseCoveredTaps(anywhere = false)

        chips.more.setOnClickListener {
            val shown = filterBar.apply(entries) { it.second }.size
            val locale = context.resources.configuration.locales[0]
            PopupMenu(context, it, Gravity.END).apply {
                fun add(label: Int, action: () -> Unit) =
                    menu.add(bulkLabel(context.getString(label), apps.size, shown, locale)).setOnMenuItemClickListener { action(); true }
                if (pausedApps.isEmpty() && count > 0) add(R.string.home_apps_pause_all, pause)
                if (apps.size > 1) add(actionLabel, switchAll)
            }.show()
        }

        // While apps are paused, the way back is in plain sight.
        chips.action.isVisible = false
        chips.action2.isVisible = pausedApps.isNotEmpty()
        chips.action2.setText(R.string.home_apps_resume)
        chips.action2.setOnClickListener {
            context.confirmGrant(context.getString(R.string.home_apps_resume)) {
                // Apps that were uninstalled since are not in the list anymore.
                val installed = apps.filter { entry(it) in pausedApps }
                changeAll {
                    // Neither what the user denied since.
                    val stored = installed.filter { UsageInsight.hasEntry(it.applicationInfo!!.uid) && state(it)?.denied != true }
                    // What could not be turned on stays for the next try.
                    val failed = stored.filterNot { setGranted(it, true, log = false)?.granted == true }
                    paused = failed.map { entry(it) }.toSet()
                    if (failed.size < stored.size) ActivityLog.add(ActivityLog.Event.APPS_RESUMED)
                }
            }
        }

        // Apps that are gone are no longer picked.
        selected.retainAll(apps.map(::entry).toSet())
        if (selecting && selected.isEmpty()) {
            selecting = false
            leaveSelection.remove()
        }
        chips.action3.isVisible = selecting
        chips.templates.isVisible = !selecting
        chips.more.isVisible = !selecting && apps.isNotEmpty() && (apps.size > 1 || pausedApps.isEmpty() && count > 0)
        if (selecting) chips.sort.isVisible = false
        if (selecting) {
            // Only what the search shows: the user does not see the other picked apps.
            fun pickedEntries() = filterBar.apply(entries) { it.second }.filter { entry(it.first) in selected }
            fun picked() = pickedEntries().map { it.first }
            chips.action.isVisible = true
            chips.action.setOnClickListener {
                // An app with a timed grant shows as on and is skipped: it must not become permanent.
                val off = picked().filterNot(::isOn)
                val change = { changeAll(::endSelection) { off.forEach { setGranted(it, true) } } }
                if (off.isEmpty()) change() else context.confirmGrant(context.getString(R.string.apps_allow), change)
            }
            chips.action2.isVisible = true
            chips.action2.setOnClickListener {
                // A failed read is not "off": such an app is turned off as well.
                val on = picked().filter { states[entry(it)]?.on != false }
                changeAll(::endSelection) { on.forEach { setGranted(it, false) } }
            }
            chips.action3.setOnClickListener {
                applyTemplate(context, pickedEntries().map { (pi, app) -> Triple(app.label, pi.packageName, pi.applicationInfo!!.uid) }) {
                    endSelection()
                    onChanged()
                }
            }
        }

        bindRows()

        // One call per app: the rows show "Allowed" until the scopes are known.
        scopes.clear()
        val read = ++scopesRead
        val uids = entries.filter { it.second.granted }.map { it.first.applicationInfo!!.uid }
        Thread {
            val found = uids.mapNotNull { uid -> runCatching { UsageInsight.scopes(uid) }.getOrNull()?.let { uid to it } }
            itemView.post {
                if (read != scopesRead || found.isEmpty()) return@post
                scopes.putAll(found)
                bindRows()
            }
        }.start()
    }

    private fun enableActions(enabled: Boolean) = listOf(chips.action, chips.action2, chips.action3).forEach { it.isEnabled = enabled }

    private fun bindRows() {
        val context = itemView.context
        val locale = context.resources.configuration.locales[0]
        // The rows are rebuilt after every change: hand the focus of a remote or keyboard to the new row of the same app.
        val focused = binding.rows.focusedChild?.tag
        binding.rows.removeAllViews()
        val shown = filterBar.apply(entries) { it.second }
        // The number of picked apps the buttons act on.
        fun showPicked() {
            val picked = shown.count { entry(it.first) in selected }
            chips.action.text = String.format(locale, "%s (%d)", context.getString(R.string.apps_allow), picked)
            chips.action2.text = String.format(locale, "%s (%d)", context.getString(R.string.apps_revoke), picked)
            chips.action3.text = String.format(locale, "%s (%d)", context.getString(R.string.apps_apply_template), picked)
            // A search may hide every picked app.
            enableActions(picked > 0)
        }
        if (selecting) showPicked() else enableActions(true)
        for ((pi, app) in shown) {
            val row = HomeAppRowBinding.inflate(LayoutInflater.from(context), binding.rows, false)
            val ai = pi.applicationInfo!!
            row.title.text = app.label
            AppIconCache.loadIconBitmapAsync(context, ai, ai.uid / 100000, row.icon)

            val needsRoot = ai.metaData?.getBoolean("moe.shizuku.client.V3_REQUIRES_ROOT") == true
            var on = false
            // Set while the code moves the switch, so only the user's tap or drag changes the access.
            var showing = false
            fun show(state: AuthorizationManager.GrantState?) {
                states[entry(pi)] = state
                on = state?.on == true
                showing = true
                row.switchWidget.isChecked = on
                showing = false
                val until = state?.timedUntil ?: 0
                // The app may use another language than the system, so format with the app's locale.
                val access = if (until > 0) context.getString(R.string.home_apps_allowed_until,
                    java.text.DateFormat.getTimeInstance(java.text.DateFormat.SHORT, locale).format(until))
                else if (on) scopes[ai.uid]?.let { scopesSummary(context, it.first, it.second) }
                    ?: context.getString(R.string.home_apps_allowed)
                else context.getString(if (state?.denied == true) R.string.home_apps_denied else R.string.home_apps_wants_access)
                filterBar.showSummary(row.summary, if (needsRoot) "$access\n${context.getString(R.string.app_management_item_summary_requires_root)}" else access, app)
                val wants = !on && state?.denied != true
                row.summary.setTextColor(if (wants) context.getColor(R.color.wants_access) else
                    MaterialColors.getColor(row.summary, com.google.android.material.R.attr.colorOnSurfaceVariant))
                // The row must not stay on once the time is over.
                if (until > 0) row.root.postDelayed({
                    if (row.root.isAttachedToWindow) AuthorizationManager.change({ state(pi) }) { show(lastState(pi)) }
                }, maxOf(until - System.currentTimeMillis(), 1000L))
            }
            show(states[entry(pi)])
            val toggle = {
                // What the row shows decides, not a new read: once a timed grant has run out, turning off
                // the row that still shows "on" would otherwise grant for good.
                val grant = !on
                fun change(configOnly: Boolean = false) {
                    var limited = false
                    if (changing.add(entry(pi))) AuthorizationManager.change({
                        setGranted(pi, grant, configOnly = configOnly) { limited = true }
                    }) {
                        changing -= entry(pi)
                        show(lastState(pi))
                        onChanged()
                        // The activity may be gone by now.
                        if (limited) runCatching { context.adbLimitedDialog { change(configOnly = true) }.show() }
                    }
                }
                // A tap or drag has moved the switch already. It follows once the screen lock is passed and the server has answered.
                show(states[entry(pi)])
                if (grant) context.confirmGrant(app.label) { change() } else change()
            }
            // With the access log on, the row shows it. Otherwise a tap on an app with access opens
            // its scopes, and on any other app it turns the access on. The switch always changes the access,
            // whether it is tapped or dragged. While apps are picked, a tap picks the row.
            row.root.refuseCoveredTaps(anywhere = false)
            row.switchWidget.refuseCoveredTaps(anywhere = false)
            row.switchWidget.setOnCheckedChangeListener { _, checked -> if (!showing && checked != on) toggle() }
            row.root.setOnClickListener {
                when {
                    selecting -> {
                        row.checkbox.toggle()
                        if (row.checkbox.isChecked) selected += entry(pi) else selected -= entry(pi)
                        if (selected.isEmpty()) endSelection() else showPicked()
                    }
                    UsageInsight.isAccessLogEnabled() -> showAccessLog(context, app.label, ai.uid, pi.packageName)
                    on -> showScopes(context, app.label, ai.uid, pi.packageName, onChanged)
                    else -> toggle()
                }
            }
            // The switch is a stop of its own for screen readers, which would only say "off, switch".
            row.switchWidget.contentDescription = app.label
            row.switchWidget.isVisible = !selecting
            row.checkbox.isVisible = selecting
            row.checkbox.isChecked = entry(pi) in selected
            // A long press picks the row and starts the selection. While it is on, it acts like a tap.
            row.root.setOnLongClickListener {
                if (selecting) row.root.performClick() else {
                    selected += entry(pi)
                    selecting = true
                    activity()?.onBackPressedDispatcher?.addCallback(leaveSelection)
                    onBind()
                }
                true
            }
            row.root.tag = entry(pi)
            binding.rows.addView(row.root, LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        }
        if (focused != null) binding.rows.post { binding.rows.findViewWithTag<View>(focused)?.requestFocus() }
    }
}

/** The apps of the last run, read-only, while the service is stopped. */
class CachedAppsViewHolder(binding: HomeSectionBinding, root: View) : HomeSectionViewHolder(binding, root) {

    companion object {
        val CREATOR = creator(::CachedAppsViewHolder)
    }

    private val filterBar = AppsFilterBar.attach(binding, ::bindRows)

    private var apps: List<Pair<AppEntry, ApplicationInfo>> = emptyList()

    /**
     * The app as Android reports it. Tsuyu may not see the package, then the stored APK path stands in:
     * it loads the icon and tells whether the app is still installed. Null once the app is gone.
     */
    private fun info(app: AppEntry): ApplicationInfo? =
        runCatching { itemView.context.packageManager.getApplicationInfo(app.packageName, 0) }.getOrNull()
            ?: ApplicationInfo().apply {
                packageName = app.packageName
                sourceDir = app.sourceDir
                publicSourceDir = app.sourceDir
                icon = app.icon
                uid = app.uid
            }.takeIf { File(app.sourceDir).exists() }

    override fun onBind() {
        @Suppress("UNCHECKED_CAST")
        apps = (data as List<AppEntry>).mapNotNull { app -> info(app)?.let { app to it } }
        filterBar.show(apps.size)
        filterBar.summary = itemView.context.getString(R.string.home_apps_stopped)
        bindRows()
    }

    private fun bindRows() {
        val context = itemView.context
        binding.rows.removeAllViews()
        for ((app, ai) in filterBar.apply(apps) { it.first }) {
            val row = HomeAppRowBinding.inflate(LayoutInflater.from(context), binding.rows, false)
            row.title.text = app.label
            filterBar.showSummary(row.summary, if (app.granted) context.getString(R.string.home_apps_allowed) else null, app)
            row.summary.isVisible = row.summary.length() > 0
            AppIconCache.loadIconBitmapAsync(context, ai, app.uid / 100000, row.icon)
            row.switchWidget.isChecked = app.granted
            row.switchWidget.isEnabled = false
            binding.rows.addView(row.root, LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        }
    }
}
