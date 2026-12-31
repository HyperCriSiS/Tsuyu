package moe.shizuku.manager.home

import android.content.res.ColorStateList
import android.text.format.DateFormat
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.appcompat.content.res.AppCompatResources
import androidx.core.view.isVisible
import com.google.android.material.card.MaterialCardView
import com.google.android.material.color.MaterialColors
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import moe.shizuku.manager.BuildConfig
import moe.shizuku.manager.R
import moe.shizuku.manager.utils.EnvironmentUtils
import moe.shizuku.manager.databinding.HomeItemContainerBinding
import moe.shizuku.manager.databinding.HomeServerStatusBinding
import moe.shizuku.manager.model.ServiceStatus
import moe.shizuku.manager.ktx.toHtml
import moe.shizuku.manager.utils.ShizukuStateMachine
import moe.shizuku.manager.utils.StartReason
import moe.shizuku.manager.utils.UsageInsight
import moe.shizuku.manager.utils.UserHandleCompat
import moe.shizuku.manager.worker.AdbStartWorker
import rikka.recyclerview.BaseViewHolder
import rikka.recyclerview.BaseViewHolder.Creator
import rikka.shizuku.Shizuku
import rikka.shizuku.ShizukuApiConstants

class ServerStatusViewHolder(private val binding: HomeServerStatusBinding, root: View, private val scope: CoroutineScope) :
    BaseViewHolder<ServiceStatus>(root) {

    private var wifiCheck: Job? = null

    companion object {
        fun creator(scope: CoroutineScope) = Creator<ServiceStatus> { inflater: LayoutInflater, parent: ViewGroup? ->
            val outer = HomeItemContainerBinding.inflate(inflater, parent, false)
            val inner = HomeServerStatusBinding.inflate(inflater, outer.root, true)
            outer.fitSection()
            ServerStatusViewHolder(inner, outer.root, scope)
        }
    }

    init {
        root.isClickable = false
        root.isFocusable = false
        binding.button1.setOnClickListener { StartActions.start(it.context, scope) }
        binding.button2.setOnClickListener { StartActions.start(it.context, scope) }
        binding.button3.setOnClickListener { StartActions.confirmStop(it.context) }
    }

    override fun onBind() {
        val context = itemView.context
        val status = data
        val running = status.isRunning
        val canStart = UserHandleCompat.myUserId() == 0

        fun color(attr: Int) = MaterialColors.getColor(itemView, attr)
        val card = itemView as MaterialCardView
        card.setCardBackgroundColor(color(if (running) R.attr.statusCardColor else com.google.android.material.R.attr.colorSurfaceContainerLow))
        card.setStrokeColor(
            if (running) ColorStateList.valueOf(color(R.attr.statusCardStrokeColor))
            else AppCompatResources.getColorStateList(context, R.color.card_stroke_color)
        )

        val starting = ShizukuStateMachine.get() == ShizukuStateMachine.State.STARTING
        binding.title.text = when {
            starting -> context.getString(R.string.notification_service_starting)
            running -> context.getString(R.string.home_status_service_is_running, context.getString(R.string.app_name))
            else -> context.getString(R.string.home_status_service_not_running, context.getString(R.string.app_name))
        }
        binding.icon.setImageResource(
            when {
                starting -> R.drawable.ic_logo_starting
                running -> R.drawable.ic_logo_running
                else -> R.drawable.ic_logo_stopped
            }
        )
        binding.icon.isActivated = running && !starting

        binding.text1.isVisible = running || !starting
        binding.text1.text = if (running) {
            val user = if (status.uid == 0) "root" else "adb"
            val version = "${status.apiVersion}.${status.patchVersion}"
            if (status.apiVersion != Shizuku.getLatestServiceVersion() || status.patchVersion != ShizukuApiConstants.SERVER_PATCH_VERSION) {
                context.getString(
                    R.string.home_status_service_version_update, user, version,
                    "${Shizuku.getLatestServiceVersion()}.${ShizukuApiConstants.SERVER_PATCH_VERSION}"
                ).toHtml()
            } else {
                // The service reports its API version (13.6); the app version is what users know.
                context.getString(R.string.home_status_service_version, user, BuildConfig.VERSION_NAME.removeSuffix("-tsuyu"))
            }
        } else {
            context.getString(if (canStart) R.string.home_status_stopped_summary else R.string.home_status_stopped_other_user)
        }

        val start = if (running) StartReason.current() else null
        binding.text2.isVisible = start != null
        if (start != null) {
            val time = DateFormat.getTimeFormat(context).format(start.time)
            binding.text2.text = when (start.reason) {
                StartReason.Reason.BOOT -> context.getString(R.string.home_status_boot_started, time)
                StartReason.Reason.UPDATE -> context.getString(R.string.home_status_started_update, time)
                StartReason.Reason.WATCHDOG -> context.getString(R.string.home_status_started_watchdog, time)
                StartReason.Reason.APP -> context.getString(R.string.home_status_started_app, UsageInsight.label(start.detail), time)
                StartReason.Reason.UNRESPONSIVE -> context.getString(R.string.home_status_started_unresponsive, time)
            }
        }

        wifiCheck?.cancel()
        if (!running && canStart) {
            wifiCheck = scope.launch {
                val waiting = withContext(Dispatchers.IO) { AdbStartWorker.isWaitingForWifi(context) }
                binding.text2.isVisible = waiting
                if (waiting) binding.text2.setText(R.string.home_status_waiting_wifi)
            }
        }

        binding.button1.isVisible = !running && canStart
        // Without root or Wireless debugging the device cannot start Tsuyu itself.
        binding.button2.isVisible = running && canStart &&
            (StartActions.isWirelessSupported() || EnvironmentUtils.isRooted())
        binding.button3.isVisible = running && canStart

        binding.method.isVisible = !running && canStart
        binding.method.setText(
            when {
                StartActions.isRootPreferred() -> R.string.home_method_root
                StartActions.isWirelessSupported() -> R.string.home_method_wireless
                else -> R.string.home_method_computer
            }
        )
    }
}
