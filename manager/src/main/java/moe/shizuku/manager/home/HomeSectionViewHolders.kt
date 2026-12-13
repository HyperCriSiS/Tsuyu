package moe.shizuku.manager.home

import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.provider.Settings
import android.text.format.DateFormat
import android.text.format.DateUtils
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import androidx.annotation.DrawableRes
import androidx.core.view.isVisible
import com.google.android.material.color.MaterialColors
import kotlinx.coroutines.CoroutineScope
import moe.shizuku.manager.Helps
import moe.shizuku.manager.R
import moe.shizuku.manager.ShizukuSettings
import moe.shizuku.manager.databinding.HomeItemContainerBinding
import moe.shizuku.manager.databinding.HomeRowBinding
import moe.shizuku.manager.databinding.HomeSectionBinding
import moe.shizuku.manager.utils.ActivityLog
import moe.shizuku.manager.utils.BootLog
import moe.shizuku.manager.utils.CustomTabsHelper
import moe.shizuku.manager.utils.EnvironmentUtils
import rikka.recyclerview.BaseViewHolder
import rikka.recyclerview.BaseViewHolder.Creator

/** A card with a title, an optional summary and a list of rows, rebuilt on every bind. */
abstract class HomeSectionViewHolder(protected val binding: HomeSectionBinding, root: View) : BaseViewHolder<Any?>(root) {

    companion object {
        fun <T : HomeSectionViewHolder> creator(create: (HomeSectionBinding, View) -> T) =
            Creator<Any?> { inflater: LayoutInflater, parent: ViewGroup? ->
                val outer = HomeItemContainerBinding.inflate(inflater, parent, false)
                val inner = HomeSectionBinding.inflate(inflater, outer.root, true)
                outer.root.isClickable = false
                outer.root.isFocusable = false
                create(inner, outer.root)
            }
    }

    enum class Mark { DONE, TODO, WARN, NONE }

    protected fun setHeader(title: Int, summary: String? = null) {
        binding.title.setText(title)
        binding.summary.isVisible = summary != null
        binding.summary.text = summary
        binding.rows.removeAllViews()
    }

    protected fun addRow(
        mark: Mark,
        title: String,
        summary: String? = null,
        @DrawableRes icon: Int = 0,
        button: Int = 0,
        onClick: ((View) -> Unit)? = null,
    ) {
        val row = HomeRowBinding.inflate(LayoutInflater.from(itemView.context), binding.rows, false)
        val iconRes = when (mark) {
            Mark.DONE -> R.drawable.ic_check_circle_24
            Mark.WARN -> R.drawable.ic_warning_24
            else -> icon
        }
        row.icon.isVisible = iconRes != 0
        if (iconRes != 0) {
            row.icon.setImageResource(iconRes)
            val attr = if (mark == Mark.TODO || mark == Mark.NONE) com.google.android.material.R.attr.colorOnSurfaceVariant
            else androidx.appcompat.R.attr.colorPrimary
            row.icon.imageTintList = ColorStateList.valueOf(MaterialColors.getColor(itemView, attr))
        }
        row.title.text = title
        row.summary.isVisible = summary != null
        row.summary.text = summary
        row.button1.isVisible = button != 0
        if (button != 0) {
            row.button1.setText(button)
            row.button1.setOnClickListener { onClick?.invoke(it) }
        }
        binding.rows.addView(row.root, LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
    }

    protected fun time(t: Long): String = DateFormat.getTimeFormat(itemView.context).format(t)
}

/** First run: the steps to pair. Later, while stopped: what may keep Tsuyu from starting. */
class ChecklistViewHolder(binding: HomeSectionBinding, root: View) : HomeSectionViewHolder(binding, root) {

    companion object {
        val CREATOR = creator(::ChecklistViewHolder)

        fun isSetupNeeded(): Boolean =
            ShizukuSettings.getLastLaunchMode() == ShizukuSettings.LaunchMethod.UNKNOWN &&
                !StartActions.isRootPreferred() && EnvironmentUtils.isTlsSupported()
    }

    override fun onBind() {
        val context = itemView.context
        val devOptions = Settings.Global.getInt(context.contentResolver, Settings.Global.DEVELOPMENT_SETTINGS_ENABLED, 0) == 1
        val openAbout: (View) -> Unit = { context.startActivity(Intent(Settings.ACTION_DEVICE_INFO_SETTINGS)) }

        if (isSetupNeeded()) {
            setHeader(R.string.home_setup_title, context.getString(R.string.home_setup_summary))
            if (devOptions) addRow(Mark.DONE, context.getString(R.string.home_setup_dev_options_done))
            else addRow(Mark.TODO, context.getString(R.string.home_setup_dev_options), context.getString(R.string.home_setup_dev_options_summary),
                R.drawable.ic_numeric_1_circle_outline_24, R.string.button_open, openAbout)
            addRow(Mark.TODO, context.getString(R.string.home_setup_pair), context.getString(R.string.home_setup_pair_summary),
                R.drawable.ic_numeric_2_circle_outline_24, R.string.button_pair) { StartActions.pair(it.context) }
            addRow(Mark.TODO, context.getString(R.string.home_setup_start), context.getString(R.string.home_setup_start_summary),
                R.drawable.ic_numeric_3_circle_outline_24)
            return
        }

        setHeader(R.string.home_check_title)
        if (StartActions.isRootPreferred()) {
            addRow(Mark.DONE, context.getString(R.string.home_check_root))
        } else {
            if (devOptions) addRow(Mark.DONE, context.getString(R.string.home_setup_dev_options_done))
            else addRow(Mark.WARN, context.getString(R.string.home_check_dev_options_off), button = R.string.button_open, onClick = openAbout)
            if (StartActions.isWirelessSupported() && EnvironmentUtils.isWifiRequired()) {
                if (isOnWifi(context)) addRow(Mark.DONE, context.getString(R.string.home_check_wifi))
                else addRow(Mark.WARN, context.getString(R.string.home_check_no_wifi), context.getString(R.string.home_check_no_wifi_summary))
            }
        }
        val last = BootLog.entries().lastOrNull()
        when (last?.event) {
            BootLog.Event.STARTED -> addRow(Mark.DONE, context.getString(R.string.home_check_last_start_ok, time(last.time)))
            BootLog.Event.FAILED -> addRow(Mark.WARN, context.getString(R.string.home_check_last_start_failed, time(last.time)), last.detail)
            BootLog.Event.WAITING_WIFI -> addRow(Mark.WARN, context.getString(R.string.home_check_last_start_waiting))
            else -> Unit
        }
    }

    private fun isOnWifi(context: Context): Boolean {
        val cm = context.getSystemService(ConnectivityManager::class.java) ?: return false
        return cm.getNetworkCapabilities(cm.activeNetwork)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
    }
}

/** The start methods besides the one the status card uses. */
class OtherWaysViewHolder(binding: HomeSectionBinding, root: View, private val scope: CoroutineScope) : HomeSectionViewHolder(binding, root) {

    companion object {
        fun creator(scope: CoroutineScope) = creator { b, r -> OtherWaysViewHolder(b, r, scope) }
    }

    override fun onBind() {
        val context = itemView.context
        val root = StartActions.isRootPreferred()
        setHeader(R.string.home_other_title)
        if (EnvironmentUtils.isRooted() && !root) {
            addRow(Mark.NONE, context.getString(R.string.home_other_root), icon = R.drawable.ic_root_24dp,
                button = R.string.home_button_start) { StartActions.startRoot(it.context) }
        }
        if (StartActions.isWirelessSupported() && root) {
            addRow(Mark.NONE, context.getString(R.string.home_other_wireless), icon = R.drawable.ic_wadb_24,
                button = R.string.home_button_start) { StartActions.startWireless(it.context, scope) }
        }
        if (EnvironmentUtils.isTlsSupported() && !ChecklistViewHolder.isSetupNeeded()) {
            addRow(Mark.NONE, context.getString(R.string.home_other_pair), icon = R.drawable.ic_baseline_link_24,
                button = R.string.button_pair) { StartActions.pair(it.context) }
        }
        if (StartActions.isWirelessSupported() || root) {
            addRow(Mark.NONE, context.getString(R.string.home_other_computer), context.getString(R.string.home_other_computer_summary),
                R.drawable.ic_adb_24dp, R.string.button_command) { StartActions.showAdbCommand(it.context) }
        }
        if (EnvironmentUtils.isTlsSupported()) {
            addRow(Mark.NONE, context.getString(R.string.home_other_guide), icon = R.drawable.ic_help_outline_24dp,
                button = R.string.button_open) { CustomTabsHelper.launchUrlOrCopy(it.context, Helps.ADB_ANDROID11.get()) }
        }
    }
}

/** Everything Tsuyu recorded, newest first, for the Log tab. */
class ActivityLogViewHolder(binding: HomeSectionBinding, root: View) : HomeSectionViewHolder(binding, root) {

    companion object {
        val CREATOR = creator(::ActivityLogViewHolder)
    }

    override fun onBind() {
        val context = itemView.context
        val entries = ActivityLog.entries().asReversed()
        val summary = when {
            !ActivityLog.isEnabled() -> context.getString(R.string.activity_log_off)
            entries.isEmpty() -> context.getString(R.string.activity_log_empty)
            else -> null
        }
        setHeader(R.string.activity_log_title, summary)
        binding.action.isVisible = entries.isNotEmpty()
        binding.action.setText(R.string.activity_log_clear)
        binding.action.setOnClickListener {
            ActivityLog.clear()
            onBind()
        }
        for (e in entries) {
            val text = when (e.event) {
                ActivityLog.Event.DEVICE_BOOT -> context.getString(R.string.boot_log_boot)
                ActivityLog.Event.BOOT_ATTEMPT -> context.getString(R.string.boot_log_attempt, e.detail)
                ActivityLog.Event.BOOT_WAITING_WIFI -> context.getString(R.string.boot_log_waiting_wifi)
                ActivityLog.Event.BOOT_PORT -> context.getString(R.string.boot_log_port, e.detail)
                ActivityLog.Event.BOOT_FAILED -> context.getString(R.string.boot_log_failed, e.detail)
                ActivityLog.Event.SERVICE_STARTED -> context.getString(R.string.boot_log_started)
                ActivityLog.Event.SERVICE_STOPPED -> context.getString(R.string.log_service_stopped)
                ActivityLog.Event.SERVICE_CRASHED -> context.getString(R.string.log_service_crashed)
                ActivityLog.Event.REQUEST_ALLOWED -> context.getString(R.string.log_request_allowed, e.detail)
                ActivityLog.Event.REQUEST_DENIED -> context.getString(R.string.log_request_denied, e.detail)
                ActivityLog.Event.ACCESS_GRANTED -> context.getString(R.string.log_access_granted, e.detail)
                ActivityLog.Event.ACCESS_REVOKED -> context.getString(R.string.log_access_revoked, e.detail)
            }
            val mark = when (e.event) {
                ActivityLog.Event.SERVICE_STARTED, ActivityLog.Event.REQUEST_ALLOWED, ActivityLog.Event.ACCESS_GRANTED -> Mark.DONE
                ActivityLog.Event.BOOT_FAILED, ActivityLog.Event.SERVICE_CRASHED -> Mark.WARN
                else -> Mark.NONE
            }
            val date = DateUtils.formatDateTime(context, e.time, DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_TIME or DateUtils.FORMAT_ABBREV_MONTH)
            addRow(mark, text, date, icon = R.drawable.ic_outline_info_24)
        }
    }
}
