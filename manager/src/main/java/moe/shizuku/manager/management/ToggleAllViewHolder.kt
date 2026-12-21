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
        if (switchWidget.isChecked) {
            setAllEnabled(false)
            switchWidget.isChecked = areAllEnabled()
        } else v.context.confirmGrant(v.context.getString(R.string.home_apps_allow_all)) {
            setAllEnabled(true)
            switchWidget.isChecked = areAllEnabled()
        }
    }

    override fun onBind() {
        switchWidget.isChecked = areAllEnabled()
    }

    override fun onBind(payloads: List<Any>) {
        switchWidget.isChecked = areAllEnabled()
    }

    override fun onRecycle() {}

    private fun setAllEnabled(enabled: Boolean) {
        val items = adapter.getItems()
        var failed = false
        for (item in items) {
            if (item is PackageInfo) {
                val pi = item
                try {
                    if (enabled) {
                        // A timed grant stays one.
                        if (!AuthorizationManager.state(pi.packageName, pi.applicationInfo!!.uid).on) {
                            AuthorizationManager.grant(pi.packageName, pi.applicationInfo!!.uid, template = true)
                        }
                    } else {
                        AuthorizationManager.revoke(pi.packageName, pi.applicationInfo!!.uid)
                    }
                } catch (e: AuthorizationManager.TemplateNotAppliedException) {
                    failed = true
                } catch (e: Exception) {}
            }
        }
        if (failed) Toast.makeText(itemView.context, R.string.scopes_not_saved, Toast.LENGTH_LONG).show()
        // As a range with a payload: the activity then reads the grants it sorts by again.
        adapter.notifyItemRangeChanged(0, items.size, Any())
    }

    private fun areAllEnabled(): Boolean {
        val items = adapter.getItems()
        if (items.size <= 1) {
            return false
        }
        for (item in items) {
            if (item is PackageInfo) {
                val pi = item
                try {
                    if (!AuthorizationManager.state(pi.packageName, pi.applicationInfo!!.uid).on) return false
                } catch (e: Exception) {
                    return false
                }
            }
        }
        return true
    }
}
