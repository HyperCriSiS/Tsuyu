package moe.shizuku.manager.home

import android.view.Gravity
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.os.Build
import android.provider.Settings
import android.text.format.DateFormat
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import androidx.annotation.DrawableRes
import androidx.core.view.isVisible
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipDrawable
import com.google.android.material.chip.ChipGroup
import com.google.android.material.color.MaterialColors
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import moe.shizuku.manager.Helps
import moe.shizuku.manager.R
import moe.shizuku.manager.ShizukuSettings
import moe.shizuku.manager.databinding.HomeItemContainerBinding
import moe.shizuku.manager.databinding.HomeRowBinding
import moe.shizuku.manager.databinding.HomeSectionBinding
import moe.shizuku.manager.utils.ActivityLog
import moe.shizuku.manager.utils.AdbEnvironment
import moe.shizuku.manager.utils.BootLog
import moe.shizuku.manager.utils.CustomTabsHelper
import moe.shizuku.manager.utils.DeathCause
import moe.shizuku.manager.utils.EnvironmentUtils
import moe.shizuku.manager.utils.SettingsPage
import moe.shizuku.manager.utils.ShizukuStateMachine
import moe.shizuku.manager.utils.TrustedWifi
import moe.shizuku.manager.utils.UsbDefault
import rikka.core.content.asActivity
import rikka.recyclerview.BaseViewHolder
import rikka.recyclerview.BaseViewHolder.Creator

/** The title of a section stands in the middle of a line as high as its actions, so it needs less room above. */
internal fun HomeItemContainerBinding.fitSection() =
    root.setContentPadding(root.contentPaddingLeft, root.resources.getDimensionPixelSize(R.dimen.card_padding_top_centered),
        root.contentPaddingRight, root.contentPaddingBottom)

/** A card with a title, an optional summary and a list of rows, rebuilt on every bind. */
abstract class HomeSectionViewHolder(protected val binding: HomeSectionBinding, root: View) : BaseViewHolder<Any?>(root) {

    companion object {
        fun <T : HomeSectionViewHolder> creator(create: (HomeSectionBinding, View) -> T) =
            Creator<Any?> { inflater: LayoutInflater, parent: ViewGroup? ->
                val outer = HomeItemContainerBinding.inflate(inflater, parent, false)
                val inner = HomeSectionBinding.inflate(inflater, outer.root, true)
                outer.fitSection()
                outer.root.isClickable = false
                outer.root.isFocusable = false
                create(inner, outer.root)
            }
    }

    // INFO: the given icon in gold, NONE: in gray.
    enum class Mark { DONE, TODO, WARN, INFO, NONE }

    // Whether a row since the last header carries a warning.
    protected var warned = false

    protected fun setHeader(title: Int, summary: String? = null) {
        binding.title.setText(title)
        binding.summary.isVisible = summary != null
        binding.summary.text = summary
        binding.rows.removeAllViews()
        warned = false
    }

    protected fun addRow(
        mark: Mark,
        title: String,
        summary: String? = null,
        @DrawableRes icon: Int = 0,
        button: Int = 0,
        onClick: ((View) -> Unit)? = null,
    ) {
        if (mark == Mark.WARN) warned = true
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
            else R.attr.goldColor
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
class ChecklistViewHolder(binding: HomeSectionBinding, root: View, private val scope: CoroutineScope) : HomeSectionViewHolder(binding, root) {

    // The TCP port that answered the last probe. The probe runs off the main thread and binds again.
    private var listeningPort: Int? = null
    private var probe: Job? = null

    companion object {
        fun creator(scope: CoroutineScope) = creator { b, r -> ChecklistViewHolder(b, r, scope) }

        fun isSetupNeeded(): Boolean =
            ShizukuSettings.getLastLaunchMode() == ShizukuSettings.LaunchMethod.UNKNOWN &&
                !StartActions.isRootPreferred() && EnvironmentUtils.isTlsSupported()
    }

    override fun onBind() {
        val context = itemView.context
        // Android masks the developer-options setting for third-party apps.
        val openDeveloperSettings: (View) -> Unit = {
            try {
                context.startActivity(Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS))
            } catch (_: android.content.ActivityNotFoundException) {
                context.startActivity(Intent(Settings.ACTION_DEVICE_INFO_SETTINGS))
            }
        }
        if (isSetupNeeded()) {
            setHeader(R.string.home_setup_title, context.getString(R.string.home_setup_summary))
            addRow(Mark.NONE, context.getString(R.string.development_settings),
                icon = R.drawable.ic_numeric_1_circle_outline_24, button = R.string.button_open,
                onClick = openDeveloperSettings)
            addRow(Mark.TODO, context.getString(R.string.home_setup_pair), context.getString(R.string.home_setup_pair_summary),
                R.drawable.ic_numeric_2_circle_outline_24, R.string.button_pair) { StartActions.pair(it.context) }
            addRow(Mark.TODO, context.getString(R.string.home_setup_start), context.getString(R.string.home_setup_start_summary),
                R.drawable.ic_numeric_3_circle_outline_24)
            return
        }

        setHeader(R.string.home_check_title)
        DeathCause.last()?.let { cause ->
            addRow(Mark.WARN, context.getString(cause.title), cause.fix(Build.MANUFACTURER, Build.VERSION.SDK_INT, UsbDefault.switches())
                ?.let { context.getString(it, context.getString(R.string.settings_keep_wireless_debugging)) })
        }
        if (StartActions.isRootPreferred()) {
            addRow(Mark.DONE, context.getString(R.string.home_check_root))
        } else {
            if (UsbDefault.switches() == true) {
                addRow(Mark.WARN, context.getString(R.string.diagnostics_usb_default), context.getString(R.string.diagnostics_hint_usb_default),
                    button = R.string.button_open) { SettingsPage.Developer.HighlightUsbConfiguration.launch(it.context) }
            }
            addRow(Mark.NONE, context.getString(R.string.development_settings),
                button = R.string.button_open, onClick = openDeveloperSettings)
            val env = AdbEnvironment.read(context).copy(listeningPort = listeningPort)
            if (env.tcpMode && env.tcpProperty <= 0) {
                probe?.cancel()
                probe = scope.launch {
                    val port = AdbEnvironment.probe(context).listeningPort
                    if (port != listeningPort) {
                        listeningPort = port
                        onBind()
                    }
                }
            }
            if (StartActions.isWirelessSupported() && env.wifiRequired) {
                if (TrustedWifi.isOnWifi(context)) addRow(Mark.DONE, context.getString(R.string.home_check_wifi))
                else addRow(Mark.WARN, context.getString(R.string.home_check_no_wifi), context.getString(R.string.home_check_no_wifi_summary))
            }
        }
        if (ShizukuSettings.getStartOnBoot(context) && StartActions.isLocalNetworkMissing(context)) {
            addRow(Mark.WARN, context.getString(R.string.home_check_local_network), context.getString(R.string.home_check_local_network_summary),
                button = R.string.button_allow) { it.context.asActivity<HomeActivity>().askForPermissions(localNetwork = true) }
        }
        val last = BootLog.ofBoot(BootLog.entries(), ShizukuStateMachine.currentBoot()).lastOrNull()
        when (last?.event) {
            BootLog.Event.STARTED -> addRow(Mark.DONE, context.getString(R.string.home_check_last_start_ok, time(last.time)))
            BootLog.Event.FAILED, BootLog.Event.RETRY -> addRow(Mark.WARN, context.getString(R.string.home_check_last_start_failed, time(last.time)), last.detail)
            BootLog.Event.WAITING_WIFI -> addRow(Mark.WARN, context.getString(R.string.home_check_last_start_waiting))
            else -> Unit
        }
        if (warned) binding.title.setText(R.string.home_check_title_warning)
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
                button = R.string.button_open) { CustomTabsHelper.launchUrlOrCopy(it.context, Helps.SETUP) }
        }
    }
}

/** Everything Tsuyu recorded, newest first, for the Log tab. */
class ActivityLogViewHolder(binding: HomeSectionBinding, root: View) : HomeSectionViewHolder(binding, root) {

    companion object {
        val CREATOR = creator(::ActivityLogViewHolder)

        /** The chosen filter, kept while the app runs; null shows everything. */
        private var filter: ActivityLog.Category? = null
    }

    private fun addFilterChips(context: Context, focus: Boolean) {
        val group = ChipGroup(context).apply {
            isSingleSelection = true
            isSelectionRequired = true
        }
        val choices = listOf(
            null to R.string.activity_log_filter_all,
            ActivityLog.Category.SERVICE to R.string.activity_log_filter_service,
            ActivityLog.Category.BOOT to R.string.activity_log_filter_boot,
            ActivityLog.Category.APPS to R.string.activity_log_filter_apps,
        )
        for ((category, label) in choices) {
            val chip = Chip(context).apply {
                setChipDrawable(ChipDrawable.createFromAttributes(context, null, 0, com.google.android.material.R.style.Widget_Material3_Chip_Filter))
                setText(label)
                isChecked = category == filter
                setOnClickListener {
                    filter = category
                    onBind()
                }
            }
            group.addView(chip)
            if (focus && category == filter) chip.post { chip.requestFocus() }
        }
        // A chip group has no gravity of its own, so it is as wide as its chips.
        binding.rows.addView(group, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            .apply { gravity = Gravity.CENTER_HORIZONTAL })
    }

    override fun onBind() {
        val context = itemView.context
        // Choosing a filter rebuilds the chips: a remote or keyboard keeps its place on the chosen one.
        val focus = binding.rows.focusedChild is ChipGroup
        val all = ActivityLog.entries().asReversed()
        val entries = all.filter { filter == null || it.event.category == filter }
        val summary = when {
            !ActivityLog.isEnabled() -> context.getString(R.string.activity_log_off)
            all.isEmpty() -> context.getString(R.string.activity_log_empty)
            entries.isEmpty() -> context.getString(R.string.activity_log_filter_empty)
            else -> null
        }
        setHeader(R.string.activity_log_title, summary)
        if (all.isNotEmpty()) addFilterChips(context, focus)
        binding.action.isVisible = all.isNotEmpty()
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
                ActivityLog.Event.START_FAILED -> context.getString(R.string.notification_service_start_failed) + " " + e.detail
                ActivityLog.Event.START_RETRY -> context.getString(R.string.wadb_notification_retry) + ": " + e.detail
                ActivityLog.Event.SERVICE_STARTED ->
                    if (e.detail.isEmpty()) context.getString(R.string.boot_log_started)
                    else context.getString(R.string.log_service_started_via, e.detail)
                ActivityLog.Event.WATCHDOG_RESTART -> context.getString(R.string.log_watchdog_restart)
                ActivityLog.Event.UNRESPONSIVE -> context.getString(R.string.log_unresponsive)
                ActivityLog.Event.PAIRED -> context.getString(R.string.log_paired)
                ActivityLog.Event.PAIRING_FAILED -> context.getString(R.string.log_pairing_failed, e.detail)
                ActivityLog.Event.APP_UPDATED -> context.getString(R.string.log_app_updated, e.detail)
                ActivityLog.Event.UPDATE_RESTART -> context.getString(R.string.log_update_restart)
                ActivityLog.Event.UPDATE_FOUND -> context.getString(R.string.log_update_found, e.detail)
                ActivityLog.Event.UPDATE_FAILED -> context.getString(R.string.log_update_failed, e.detail)
                ActivityLog.Event.SERVICE_STOPPED -> context.getString(
                    if (e.detail == ActivityLog.DETAIL_IDLE) R.string.log_idle_stop else R.string.log_service_stopped)
                ActivityLog.Event.SERVICE_CRASHED -> context.getString(DeathCause.of(e.detail)?.title ?: R.string.log_service_crashed)
                ActivityLog.Event.REQUEST_ALLOWED -> context.getString(R.string.log_request_allowed, e.detail)
                ActivityLog.Event.REQUEST_DENIED -> context.getString(R.string.log_request_denied, e.detail)
                ActivityLog.Event.REQUEST_BLOCKED -> context.getString(R.string.log_request_blocked, e.detail)
                ActivityLog.Event.ACCESS_GRANTED -> context.getString(R.string.log_access_granted, e.detail)
                ActivityLog.Event.ACCESS_REVOKED -> context.getString(R.string.log_access_revoked, e.detail)
                ActivityLog.Event.ACCESS_REVOKED_UNUSED -> context.getString(R.string.log_access_revoked_unused, e.detail)
                ActivityLog.Event.ACCESS_LOST -> context.getString(R.string.log_access_lost)
                ActivityLog.Event.APPS_PAUSED -> context.getString(R.string.log_apps_paused)
                ActivityLog.Event.APPS_RESUMED -> context.getString(R.string.log_apps_resumed)
                ActivityLog.Event.USER_SERVICE_FAILED -> context.getString(R.string.log_user_service_failed, e.detail)
            }
            // The app may use another language than the system, so format with the app's locale.
            val date = java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.MEDIUM, java.text.DateFormat.SHORT,
                context.resources.configuration.locales[0]).format(e.time)
            // Entries of one start attempt show the same number.
            addRow(Mark.INFO, text, if (e.start.isEmpty()) date else "$date · #${e.start}", icon = logIcon(e.event))
        }
    }
}

/** The icon of a log entry: check or warning for an outcome, clock for a step on the way, lock for access, "i" for the rest. */
@DrawableRes
internal fun logIcon(event: ActivityLog.Event): Int = when (event) {
    ActivityLog.Event.SERVICE_STARTED, ActivityLog.Event.PAIRED -> R.drawable.ic_check_circle_24
    ActivityLog.Event.START_FAILED, ActivityLog.Event.BOOT_FAILED, ActivityLog.Event.SERVICE_CRASHED, ActivityLog.Event.UNRESPONSIVE,
    ActivityLog.Event.PAIRING_FAILED, ActivityLog.Event.UPDATE_FAILED, ActivityLog.Event.USER_SERVICE_FAILED,
    ActivityLog.Event.ACCESS_LOST -> R.drawable.ic_warning_24
    ActivityLog.Event.BOOT_ATTEMPT, ActivityLog.Event.BOOT_WAITING_WIFI, ActivityLog.Event.BOOT_PORT, ActivityLog.Event.START_RETRY,
    ActivityLog.Event.WATCHDOG_RESTART, ActivityLog.Event.UPDATE_RESTART -> R.drawable.ic_schedule_24
    ActivityLog.Event.REQUEST_ALLOWED, ActivityLog.Event.ACCESS_GRANTED, ActivityLog.Event.APPS_RESUMED -> R.drawable.ic_lock_open_24
    ActivityLog.Event.REQUEST_DENIED, ActivityLog.Event.REQUEST_BLOCKED, ActivityLog.Event.ACCESS_REVOKED,
    ActivityLog.Event.ACCESS_REVOKED_UNUSED, ActivityLog.Event.APPS_PAUSED -> R.drawable.ic_lock_24
    ActivityLog.Event.DEVICE_BOOT, ActivityLog.Event.APP_UPDATED, ActivityLog.Event.UPDATE_FOUND,
    ActivityLog.Event.SERVICE_STOPPED -> R.drawable.ic_outline_info_24
}
