package moe.shizuku.manager.home

import android.content.pm.PackageInfo
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import androidx.core.view.isVisible
import moe.shizuku.manager.R
import moe.shizuku.manager.authorization.AuthorizationManager
import moe.shizuku.manager.databinding.HomeAppRowBinding
import moe.shizuku.manager.databinding.HomeItemContainerBinding
import moe.shizuku.manager.databinding.HomeSectionBinding
import moe.shizuku.manager.utils.ActivityLog
import moe.shizuku.manager.utils.AppIconCache
import rikka.recyclerview.BaseViewHolder
import rikka.recyclerview.BaseViewHolder.Creator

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

    init {
        binding.title.setText(R.string.tab_apps)
    }

    // Binder calls fail when the service dies while the list is shown; the card hides on the next reload.
    private fun granted(pi: PackageInfo) =
        runCatching { AuthorizationManager.granted(pi.packageName, pi.applicationInfo!!.uid) }.getOrDefault(false)

    private fun setGranted(pi: PackageInfo, on: Boolean) {
        val ai = pi.applicationInfo!!
        val label = ai.loadLabel(itemView.context.packageManager).toString()
        try {
            if (on) {
                AuthorizationManager.grant(pi.packageName, ai.uid)
                ActivityLog.add(ActivityLog.Event.ACCESS_GRANTED, label)
            } else {
                AuthorizationManager.revoke(pi.packageName, ai.uid)
                ActivityLog.add(ActivityLog.Event.ACCESS_REVOKED, label)
            }
        } catch (ignored: Exception) {
            // adb without the needed permission (the card above explains this), or the service died.
        }
    }

    override fun onBind() {
        val context = itemView.context
        val apps = data
        val count = apps.count { granted(it) }
        binding.summary.isVisible = true
        binding.summary.text = if (apps.isEmpty()) context.getString(R.string.home_apps_empty)
        else context.getString(R.string.home_apps_summary, count, apps.size)
        binding.rows.removeAllViews()

        val allGranted = count == apps.size
        binding.action.isVisible = apps.size > 1
        binding.action.setText(if (allGranted) R.string.home_apps_revoke_all else R.string.home_apps_allow_all)
        binding.action.setOnClickListener {
            apps.filter { granted(it) == allGranted }.forEach { setGranted(it, !allGranted) }
            onChanged()
        }

        for (pi in apps) {
            val row = HomeAppRowBinding.inflate(LayoutInflater.from(context), binding.rows, false)
            val ai = pi.applicationInfo!!
            row.title.text = ai.loadLabel(context.packageManager)
            AppIconCache.loadIconBitmapAsync(context, ai, ai.uid / 100000, row.icon)

            fun refresh() {
                val on = granted(pi)
                row.switchWidget.isChecked = on
                row.summary.setText(if (on) R.string.home_apps_allowed else R.string.home_apps_wants_access)
            }
            refresh()
            row.root.setOnClickListener {
                setGranted(pi, !granted(pi))
                refresh()
                onChanged()
            }
            binding.rows.addView(row.root, LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        }
    }
}
