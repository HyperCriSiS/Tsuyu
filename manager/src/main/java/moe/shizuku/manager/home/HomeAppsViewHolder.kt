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

    private fun granted(pi: PackageInfo) = AuthorizationManager.granted(pi.packageName, pi.applicationInfo!!.uid)

    override fun onBind() {
        val context = itemView.context
        val apps = data
        val count = apps.count { granted(it) }
        binding.summary.isVisible = true
        binding.summary.text = if (apps.isEmpty()) context.getString(R.string.home_apps_empty)
        else context.getString(R.string.home_apps_summary, count, apps.size)
        binding.rows.removeAllViews()

        for (pi in apps) {
            val row = HomeAppRowBinding.inflate(LayoutInflater.from(context), binding.rows, false)
            val ai = pi.applicationInfo!!
            val label = ai.loadLabel(context.packageManager).toString()
            row.title.text = label
            AppIconCache.loadIconBitmapAsync(context, ai, ai.uid / 100000, row.icon)

            fun refresh() {
                val on = granted(pi)
                row.switchWidget.isChecked = on
                row.summary.setText(if (on) R.string.home_apps_allowed else R.string.home_apps_wants_access)
            }
            refresh()
            row.root.setOnClickListener {
                try {
                    if (granted(pi)) {
                        AuthorizationManager.revoke(pi.packageName, ai.uid)
                        ActivityLog.add(ActivityLog.Event.ACCESS_REVOKED, label)
                    } else {
                        AuthorizationManager.grant(pi.packageName, ai.uid)
                        ActivityLog.add(ActivityLog.Event.ACCESS_GRANTED, label)
                    }
                } catch (ignored: SecurityException) {
                    // adb without the needed permission; the card above explains this.
                }
                refresh()
                onChanged()
            }
            binding.rows.addView(row.root, LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        }
    }
}
