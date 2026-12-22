package moe.shizuku.manager.home

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.core.view.isVisible
import androidx.core.widget.NestedScrollView
import moe.shizuku.manager.R
import moe.shizuku.manager.app.AppAlertDialogBuilder
import moe.shizuku.manager.authorization.sanitizeLabel
import moe.shizuku.manager.databinding.HomeAppRowBinding
import moe.shizuku.manager.databinding.HomeFrozenBinding
import moe.shizuku.manager.databinding.HomeItemContainerBinding
import moe.shizuku.manager.utils.AppIconCache
import moe.shizuku.manager.utils.FrozenApp
import moe.shizuku.manager.utils.FrozenApps
import moe.shizuku.manager.utils.ShizukuSystemApis
import moe.shizuku.manager.utils.UserHandleCompat
import rikka.recyclerview.BaseViewHolder
import rikka.recyclerview.BaseViewHolder.Creator
import rikka.shizuku.Shizuku

/** Opens the list of the apps that tools froze. */
class FrozenAppsViewHolder(root: View, onRestored: () -> Unit) : BaseViewHolder<Any?>(root) {

    companion object {
        fun creator(onRestored: () -> Unit) = Creator<Any> { inflater: LayoutInflater, parent: ViewGroup? ->
            val outer = HomeItemContainerBinding.inflate(inflater, parent, false)
            HomeFrozenBinding.inflate(inflater, outer.root, true)
            FrozenAppsViewHolder(outer.root, onRestored)
        }
    }

    init {
        root.setOnClickListener { showFrozenApps(it.context, onRestored) }
    }
}

/** An app of the list with what the row shows. */
private class FrozenRow(val app: FrozenApp, val label: String, val summary: String, val info: ApplicationInfo?, val possible: Boolean)

private fun load(context: Context): List<FrozenRow>? {
    val found = FrozenApps.load() ?: return null
    val pm = context.packageManager
    val root = runCatching { Shizuku.getUid() == 0 }.getOrDefault(false)
    fun info(packageName: String, userId: Int) =
        ShizukuSystemApis.getPackageInfo(packageName, PackageManager.MATCH_UNINSTALLED_PACKAGES.toLong(), userId)?.applicationInfo
    fun label(info: ApplicationInfo?, packageName: String) =
        info?.let { sanitizeLabel(it.loadLabel(pm)) }.orEmpty().ifEmpty { packageName }
    return found.map { app ->
        val info = info(app.packageName, app.userId)
        // A tool is shown by its name while it is installed.
        fun by(state: Int, who: String) = context.getString(state) + when (who) {
            FrozenApps.UNKNOWN -> ""
            FrozenApps.ADB, FrozenApps.ROOT -> " \u00b7 $who"
            else -> " \u00b7 " + label(info(who, app.userId), who)
        }
        val possible = root || !app.needsRoot
        val summary = listOfNotNull(
            if (app.hidden) context.getString(R.string.frozen_hidden) else null,
            app.disabledBy?.let { by(R.string.frozen_disabled, it) },
            *app.suspendedBy.sorted().map { by(R.string.frozen_suspended, it) }.toTypedArray(),
            if (possible) null else context.getString(R.string.app_management_item_summary_requires_root),
        ).joinToString("\n")
        val profile = if (app.userId == UserHandleCompat.myUserId()) "" else " (${app.userId})"
        FrozenRow(app, label(info, app.packageName) + profile, summary, info, possible)
    }.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.label })
}

/**
 * Finds the frozen apps, lets the user pick some and brings these back. Then calls [onRestored]: Android does
 * not tell this app about one that is not hidden anymore.
 */
fun showFrozenApps(context: Context, onRestored: () -> Unit) {
    val pad = (16 * context.resources.displayMetrics.density).toInt()
    // Reading all of the packages can take a while on a phone with many apps.
    val waiting = AppAlertDialogBuilder(context)
        .setTitle(R.string.frozen_title)
        .setView(ProgressBar(context).apply { setPadding(0, pad, 0, pad) })
        .setNegativeButton(android.R.string.cancel, null)
        .show()
    Thread {
        val rows = load(context)
        main.post {
            if (!isShowing(context) || !waiting.isShowing) return@post
            waiting.dismiss()
            showFrozenApps(context, rows, onRestored)
        }
    }.start()
}

private fun showFrozenApps(context: Context, rows: List<FrozenRow>?, onRestored: () -> Unit) {
    if (rows.isNullOrEmpty()) {
        AppAlertDialogBuilder(context)
            .setTitle(R.string.frozen_title)
            .setMessage(if (rows == null) R.string.frozen_not_read else R.string.frozen_empty)
            .setPositiveButton(android.R.string.ok, null)
            .show()
        return
    }
    val pad = (8 * context.resources.displayMetrics.density).toInt()
    val list = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(pad * 3, pad, pad * 3, 0)
    }
    val picked = HashSet<FrozenRow>()
    lateinit var dialog: AlertDialog
    fun showPicked() = dialog.getButton(AlertDialog.BUTTON_POSITIVE).run {
        text = String.format(context.resources.configuration.locales[0], "%s (%d)", context.getString(R.string.frozen_restore), picked.size)
        isEnabled = picked.isNotEmpty()
    }
    val boxes = rows.map { row ->
        val view = HomeAppRowBinding.inflate(LayoutInflater.from(context), list, true)
        view.title.text = row.label
        view.summary.text = row.summary
        row.info?.let { AppIconCache.loadIconBitmapAsync(context, it, it.uid / 100000, view.icon) }
        view.switchWidget.isVisible = false
        view.checkbox.isVisible = true
        view.checkbox.isEnabled = row.possible
        view.row.isEnabled = row.possible
        view.checkbox.setOnCheckedChangeListener { _, checked ->
            if (checked) picked += row else picked -= row
            showPicked()
        }
        if (row.possible) view.row.setOnClickListener { view.checkbox.toggle() }
        view.checkbox
    }
    // Android does not say who hid an app, nor before Android 9 who suspended it. A work policy may have done
    // it, so those are picked one by one.
    val all = boxes.filterIndexed { i, _ -> rows[i].possible && !rows[i].app.hidden && FrozenApps.UNKNOWN !in rows[i].app.suspendedBy }
    dialog = AppAlertDialogBuilder(context)
        .setTitle(R.string.frozen_title)
        .setMessage(R.string.frozen_message)
        .setView(NestedScrollView(context).apply { addView(list) })
        .setPositiveButton(R.string.frozen_restore, null)
        .setNegativeButton(android.R.string.cancel, null)
        .apply { if (all.size > 1) setNeutralButton(R.string.scope_services_select_all, null) }
        .show()
    showPicked()
    // Set here, so the dialog stays open.
    dialog.getButton(AlertDialog.BUTTON_NEUTRAL)?.setOnClickListener {
        val check = all.any { !it.isChecked }
        all.forEach { it.isChecked = check }
    }
    dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
        dialog.dismiss()
        val chosen = picked.toList()
        Thread {
            chosen.forEach { FrozenApps.restore(it.app) }
            // What Android really did counts, not what the calls answered.
            val left = load(context)
            val failed = chosen.filter { row -> left?.any { it.app.packageName == row.app.packageName && it.app.userId == row.app.userId } == true }
            main.post {
                if (!isShowing(context)) return@post
                onRestored()
                if (left != null) Toast.makeText(context, if (failed.isEmpty()) context.getString(R.string.frozen_restored, chosen.size)
                    else context.getString(R.string.frozen_still, failed.joinToString { it.label }), Toast.LENGTH_LONG).show()
                if (left == null || left.isNotEmpty()) showFrozenApps(context, left, onRestored)
            }
        }.start()
    }
}
