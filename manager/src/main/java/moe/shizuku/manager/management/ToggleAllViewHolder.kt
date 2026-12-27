package moe.shizuku.manager.management

import android.content.pm.PackageInfo
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import moe.shizuku.manager.R
import moe.shizuku.manager.authorization.AuthorizationManager
import moe.shizuku.manager.authorization.confirmGrant
import moe.shizuku.manager.databinding.AppListToggleAllBinding
import moe.shizuku.manager.management.AppsAdapter.HeaderMarker
import rikka.recyclerview.BaseViewHolder
import rikka.recyclerview.BaseViewHolder.Creator

class ToggleAllViewHolder(private val binding: AppListToggleAllBinding) : BaseViewHolder<HeaderMarker>(binding.root), View.OnClickListener {

    companion object {
        @JvmField
        val CREATOR = Creator<HeaderMarker> { inflater: LayoutInflater, parent: ViewGroup? -> ToggleAllViewHolder(AppListToggleAllBinding.inflate(inflater, parent, false)) }
    }

    private val switchWidget get() = binding.switchWidget

    init {
        itemView.filterTouchesWhenObscured = true
        itemView.setOnClickListener(this)
    }

    override fun onClick(v: View) {
        // What the switch shows decides, not a new read: turning off must never grant.
        if (switchWidget.isChecked) setAllEnabled(false)
        else v.context.confirmGrant(v.context.getString(R.string.home_apps_allow_all)) { setAllEnabled(true) }
    }

    override fun onBind() {
        switchWidget.isChecked = areAllEnabled()
    }

    override fun onBind(payloads: List<Any>) {
        switchWidget.isChecked = areAllEnabled()
    }

    override fun onRecycle() {}

    private fun setAllEnabled(enabled: Boolean) {
        // The rows may not show a change yet that is on its way.
        if (AuthorizationManager.pendingChanges > 0) return
        val adapter = adapter
        val apps = adapter.getItems<Any>().filterIsInstance<PackageInfo>()
        var failed = false
        AuthorizationManager.change({
            for (pi in apps) {
                val uid = pi.applicationInfo!!.uid
                try {
                    if (enabled) {
                        // A timed grant stays one.
                        if (!AuthorizationManager.state(pi.packageName, uid).on) {
                            AuthorizationManager.grant(pi.packageName, uid, template = true)
                        }
                    } else {
                        AuthorizationManager.revoke(pi.packageName, uid)
                    }
                    AuthorizationManager.state(pi.packageName, uid)
                } catch (e: AuthorizationManager.TemplateNotAppliedException) {
                    failed = true
                } catch (e: Exception) {}
            }
        }) {
            if (failed) Toast.makeText(itemView.context, R.string.scopes_not_saved, Toast.LENGTH_LONG).show()
            // As a range with a payload: the activity then reads the grants it sorts by again.
            adapter.notifyItemRangeChanged(0, adapter.itemCount, Any())
        }
    }

    private fun areAllEnabled(): Boolean {
        val items = adapter.getItems()
        if (items.size <= 1) {
            return false
        }
        for (item in items) {
            if (item is PackageInfo) {
                if (AuthorizationManager.lastState(item.packageName, item.applicationInfo!!.uid)?.on != true) return false
            }
        }
        return true
    }
}
