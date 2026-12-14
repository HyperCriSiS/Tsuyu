package moe.shizuku.manager.home

import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import androidx.core.view.isVisible
import moe.shizuku.manager.R
import moe.shizuku.manager.ShizukuSettings
import moe.shizuku.manager.authorization.AuthorizationManager
import moe.shizuku.manager.databinding.HomeAppRowBinding
import moe.shizuku.manager.databinding.HomeItemContainerBinding
import moe.shizuku.manager.databinding.HomeSectionBinding
import moe.shizuku.manager.management.AppEntry
import moe.shizuku.manager.management.AppsFilterBar
import moe.shizuku.manager.utils.ActivityLog
import moe.shizuku.manager.utils.AppIconCache
import moe.shizuku.manager.utils.UsageInsight
import rikka.recyclerview.BaseViewHolder
import java.io.File
import rikka.recyclerview.BaseViewHolder.Creator

/** How "Pause all" remembers an app. A reinstalled app has another UID and is not turned on again. */
internal fun pausedEntry(packageName: String, uid: Int) = "$packageName:$uid"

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
            outer.root.isClickable = false
            outer.root.isFocusable = false
            HomeAppsViewHolder(inner, outer.root, onChanged)
        }
    }

    private val filterBar = AppsFilterBar.attach(binding, ::bindRows)

    init {
        binding.title.setText(R.string.tab_apps)
    }

    // Binder calls fail when the service dies while the list is shown; the card hides on the next reload.
    private fun granted(pi: PackageInfo) =
        runCatching { AuthorizationManager.granted(pi.packageName, pi.applicationInfo!!.uid) }.getOrDefault(false)

    /** Milliseconds the timed grant of the app still lasts, 0 without one. */
    private fun timedRemaining(pi: PackageInfo) =
        runCatching { AuthorizationManager.timedRemaining(pi.applicationInfo!!.uid) }.getOrDefault(0)

    /** Allowed for good or for a limited time. */
    private fun isOn(pi: PackageInfo) = granted(pi) || timedRemaining(pi) > 0

    /** Built once per bind: labels and grants cost a call each, typing only filters. */
    private var entries: List<Pair<PackageInfo, AppEntry>> = emptyList()

    private fun entry(pi: PackageInfo) = pausedEntry(pi.packageName, pi.applicationInfo!!.uid)

    /** The apps that "Pause all" turned off, so that "Resume" turns exactly these back on. */
    private var paused: Set<String>
        get() = ShizukuSettings.getPreferences().getStringSet("paused_apps", emptySet())!!
        set(value) = ShizukuSettings.getPreferences().edit().putStringSet("paused_apps", value).apply()

    private fun setGranted(pi: PackageInfo, on: Boolean, log: Boolean = true) {
        val ai = pi.applicationInfo!!
        val label = ai.loadLabel(itemView.context.packageManager).toString()
        try {
            if (on) {
                AuthorizationManager.grant(pi.packageName, ai.uid)
                if (log) ActivityLog.add(ActivityLog.Event.ACCESS_GRANTED, label)
                // Turned on by hand while paused: no longer waiting for "Resume".
                paused.let { if (entry(pi) in it) paused = it - entry(pi) }
            } else {
                AuthorizationManager.revoke(pi.packageName, ai.uid)
                if (log) ActivityLog.add(ActivityLog.Event.ACCESS_REVOKED, label)
            }
        } catch (ignored: Exception) {
            // adb without the needed permission (the card above explains this), or the service died.
        }
    }

    override fun onBind() {
        val context = itemView.context
        val apps = data
        entries = apps.map {
            it to AppEntry(it.packageName, it.applicationInfo!!.loadLabel(context.packageManager).toString(), isOn(it))
        }
        val count = entries.count { it.second.granted }
        binding.summary.isVisible = true
        val pausedApps = paused
        binding.summary.text = when {
            apps.isEmpty() -> context.getString(R.string.home_apps_empty)
            pausedApps.isEmpty() -> context.getString(R.string.home_apps_summary, count, apps.size)
            else -> context.getString(R.string.home_apps_paused) + "\n" + context.getString(R.string.home_apps_summary, count, apps.size)
        }
        filterBar.show(apps.size)

        val allGranted = count == apps.size
        binding.action.isVisible = apps.size > 1
        binding.action.setText(if (allGranted) R.string.home_apps_revoke_all else R.string.home_apps_allow_all)
        binding.action.setOnClickListener {
            apps.filter { isOn(it) == allGranted }.forEach { setGranted(it, !allGranted) }
            onChanged()
        }

        binding.action2.isVisible = pausedApps.isNotEmpty() || count > 0
        binding.action2.setText(if (pausedApps.isEmpty()) R.string.home_apps_pause_all else R.string.home_apps_resume)
        binding.action2.setOnClickListener {
            if (pausedApps.isEmpty()) {
                val on = apps.filter { isOn(it) }
                // A timed grant just ends: "Resume" would turn it into a permanent one.
                val permanent = on.filter { granted(it) }
                on.forEach { setGranted(it, false, log = false) }
                // Keep only what was really turned off, for adb without the needed permission.
                paused = permanent.filterNot { granted(it) }.map { entry(it) }.toSet()
                if (on.any { !isOn(it) }) ActivityLog.add(ActivityLog.Event.APPS_PAUSED)
            } else {
                // Apps that were uninstalled since are not in the list anymore.
                val stored = apps.filter { entry(it) in pausedApps }
                stored.forEach { setGranted(it, true, log = false) }
                // What could not be turned on stays for the next try.
                val failed = stored.filterNot { granted(it) }
                paused = failed.map { entry(it) }.toSet()
                if (failed.size < stored.size) ActivityLog.add(ActivityLog.Event.APPS_RESUMED)
            }
            onChanged()
        }

        bindRows()
    }

    private fun bindRows() {
        val context = itemView.context
        // The rows are rebuilt after every change: hand the focus of a remote or keyboard to the new row of the same app.
        val focused = binding.rows.focusedChild?.tag
        binding.rows.removeAllViews()
        for ((pi, app) in filterBar.apply(entries) { it.second }) {
            val row = HomeAppRowBinding.inflate(LayoutInflater.from(context), binding.rows, false)
            val ai = pi.applicationInfo!!
            row.title.text = app.label
            AppIconCache.loadIconBitmapAsync(context, ai, ai.uid / 100000, row.icon)

            fun refresh() {
                val timed = if (granted(pi)) 0 else timedRemaining(pi)
                val on = timed > 0 || granted(pi)
                row.switchWidget.isChecked = on
                // The app may use another language than the system, so format with the app's locale.
                row.summary.text = if (timed > 0) context.getString(R.string.home_apps_allowed_until,
                    java.text.DateFormat.getTimeInstance(java.text.DateFormat.SHORT, context.resources.configuration.locales[0])
                        .format(System.currentTimeMillis() + timed))
                else context.getString(when {
                    on -> R.string.home_apps_allowed
                    runCatching { AuthorizationManager.denied(ai.uid) }.getOrDefault(false) -> R.string.home_apps_denied
                    else -> R.string.home_apps_wants_access
                })
            }
            refresh()
            val toggle = View.OnClickListener {
                setGranted(pi, !isOn(pi))
                refresh()
                onChanged()
            }
            // With the access log on, the row shows it and only the switch changes the access.
            if (UsageInsight.isAccessLogEnabled()) {
                row.switchWidget.setOnClickListener(toggle)
                row.root.setOnClickListener { showAccessLog(context, app.label, ai.uid) }
            } else row.root.setOnClickListener(toggle)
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
        setHeader(R.string.tab_apps, itemView.context.getString(R.string.home_apps_stopped))
        filterBar.show(apps.size)
        bindRows()
    }

    private fun bindRows() {
        val context = itemView.context
        binding.rows.removeAllViews()
        for ((app, ai) in filterBar.apply(apps) { it.first }) {
            val row = HomeAppRowBinding.inflate(LayoutInflater.from(context), binding.rows, false)
            row.title.text = app.label
            row.summary.isVisible = app.granted
            row.summary.setText(R.string.home_apps_allowed)
            AppIconCache.loadIconBitmapAsync(context, ai, app.uid / 100000, row.icon)
            row.switchWidget.isChecked = app.granted
            row.switchWidget.isEnabled = false
            binding.rows.addView(row.root, LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        }
    }
}
