package moe.shizuku.manager.management

import android.content.Context
import android.content.pm.PackageInfo
import android.text.TextUtils
import android.text.method.LinkMovementMethod
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.content.res.AppCompatResources
import moe.shizuku.manager.app.AppAlertDialogBuilder
import kotlinx.coroutines.Job
import moe.shizuku.manager.Helps
import android.widget.Toast
import moe.shizuku.manager.R
import moe.shizuku.manager.authorization.AuthorizationManager
import moe.shizuku.manager.authorization.confirmGrant
import moe.shizuku.manager.authorization.sanitizeLabel
import moe.shizuku.manager.databinding.AppListItemBinding
import moe.shizuku.manager.ktx.toHtml
import moe.shizuku.manager.utils.AppIconCache
import moe.shizuku.manager.utils.ShizukuSystemApis
import moe.shizuku.manager.utils.UserHandleCompat
import rikka.html.text.HtmlCompat
import rikka.recyclerview.BaseRecyclerViewAdapter
import rikka.recyclerview.BaseViewHolder
import rikka.recyclerview.BaseViewHolder.Creator
import rikka.shizuku.Shizuku

class AppViewHolder(private val binding: AppListItemBinding) : BaseViewHolder<PackageInfo>(binding.root), View.OnClickListener {

    companion object {
        @JvmField
        val CREATOR = Creator<PackageInfo> { inflater: LayoutInflater, parent: ViewGroup? -> AppViewHolder(AppListItemBinding.inflate(inflater, parent, false)) }
    }


    private val icon get() = binding.icon
    private val name get() = binding.title
    private val pkg get() = binding.summary
    private val switchWidget get() = binding.switchWidget
    private val root get() = binding.requiresRoot

    init {
        itemView.filterTouchesWhenObscured = true
        itemView.setOnClickListener(this)
    }

    private inline val packageName get() = data.packageName
    private inline val ai get() = data.applicationInfo!!
    private inline val uid get() = ai.uid

    private var loadIconJob: Job? = null

    override fun onClick(v: View) {
        val context = v.context
        // By the time of the change this row may show another app.
        val pi = data
        val adapter = adapter
        // What the switch shows decides, not a new read: turning off must never grant. A timed
        // grant shows as on, so a tap ends it instead of making it permanent.
        if (switchWidget.isChecked) setAccess(context, pi, adapter, false)
        else context.confirmGrant(sanitizeLabel(ai.loadLabel(context.packageManager))) { setAccess(context, pi, adapter, true) }
    }

    private fun change(pi: PackageInfo, adapter: BaseRecyclerViewAdapter<*>, work: () -> Unit, done: () -> Unit = {}) =
        AuthorizationManager.change({
            work()
            AuthorizationManager.state(pi.packageName, pi.applicationInfo!!.uid)
        }) {
            done()
            // As a range with a payload: the activity then reads the grants it sorts by again. Also for the switch of all apps.
            adapter.notifyItemRangeChanged(0, adapter.itemCount, Any())
        }

    private fun setAccess(context: Context, pi: PackageInfo, adapter: BaseRecyclerViewAdapter<*>, grant: Boolean) {
        val uid = pi.applicationInfo!!.uid
        var error: Throwable? = null
        var limited = false
        change(pi, adapter, {
            error = runCatching {
                if (!grant) {
                    AuthorizationManager.revoke(pi.packageName, uid)
                } else {
                    AuthorizationManager.grant(pi.packageName, uid, template = true)
                }
            }.exceptionOrNull()
            limited = error is SecurityException && runCatching { Shizuku.getUid() }.getOrDefault(0) != 0
        }) {
            if (error is AuthorizationManager.TemplateNotAppliedException) {
                Toast.makeText(context, R.string.scopes_not_saved, Toast.LENGTH_LONG).show()
            }
            if (limited) {
                val dialog = AppAlertDialogBuilder(context)
                        .setTitle(R.string.app_management_dialog_adb_is_limited_title)
                        .setMessage((context.getString(R.string.app_management_dialog_adb_is_limited_message, Helps.ADB_PERMISSION) +
                            "<p>" + TextUtils.htmlEncode(context.getString(R.string.adb_limited_allow_anyway_note)))
                            .toHtml(HtmlCompat.FROM_HTML_OPTION_TRIM_WHITESPACE))
                        .setPositiveButton(android.R.string.ok, null)
                        .setNeutralButton(R.string.adb_limited_allow_anyway) { _, _ ->
                            change(pi, adapter, { AuthorizationManager.grant(pi.packageName, uid, configOnly = true, template = true) })
                        }
                        .create()
                dialog.setOnShowListener {
                    (it as AlertDialog).findViewById<TextView>(android.R.id.message)?.movementMethod = LinkMovementMethod.getInstance()
                }
                try {
                    dialog.show()
                } catch (ignored: Throwable) {
                }
            }
        }
    }

    override fun onBind() {
        val pm = itemView.context.packageManager
        val userId = UserHandleCompat.getUserId(uid)
        icon.setImageDrawable(ai.loadIcon(pm))
        name.text = if (userId != UserHandleCompat.myUserId()) {
            val userInfo = ShizukuSystemApis.getUserInfo(userId)
            "${ai.loadLabel(pm)} - ${userInfo.name} ($userId)"
        } else {
            ai.loadLabel(pm)
        }
        pkg.text = ai.packageName
        showAccess()
        root.visibility = if (ai.metaData != null && ai.metaData.getBoolean("moe.shizuku.client.V3_REQUIRES_ROOT")) View.VISIBLE else View.GONE

        loadIconJob = AppIconCache.loadIconBitmapAsync(context, ai, ai.uid / 100000, icon)
    }

    override fun onBind(payloads: List<Any>) = showAccess()

    private fun showAccess() {
        switchWidget.isChecked = AuthorizationManager.lastState(packageName, uid)?.on == true
    }

    override fun onRecycle() {
        if (loadIconJob?.isActive == true) {
            loadIconJob?.cancel()
        }
    }
}
