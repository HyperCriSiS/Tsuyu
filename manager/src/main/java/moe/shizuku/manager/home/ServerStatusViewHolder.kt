package moe.shizuku.manager.home

import android.content.res.ColorStateList
import android.text.format.DateFormat
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.core.view.isVisible
import com.google.android.material.card.MaterialCardView
import com.google.android.material.color.MaterialColors
import kotlinx.coroutines.CoroutineScope
import moe.shizuku.manager.BuildConfig
import moe.shizuku.manager.R
import moe.shizuku.manager.utils.EnvironmentUtils
import moe.shizuku.manager.databinding.HomeItemContainerBinding
import moe.shizuku.manager.databinding.HomeServerStatusBinding
import moe.shizuku.manager.model.ServiceStatus
import moe.shizuku.manager.ktx.toHtml
import moe.shizuku.manager.utils.BootLog
import moe.shizuku.manager.utils.UserHandleCompat
import rikka.recyclerview.BaseViewHolder
import rikka.recyclerview.BaseViewHolder.Creator
import rikka.shizuku.Shizuku
import rikka.shizuku.ShizukuApiConstants

class ServerStatusViewHolder(private val binding: HomeServerStatusBinding, root: View, scope: CoroutineScope) :
    BaseViewHolder<ServiceStatus>(root) {

    companion object {
        fun creator(scope: CoroutineScope) = Creator<ServiceStatus> { inflater: LayoutInflater, parent: ViewGroup? ->
            val outer = HomeItemContainerBinding.inflate(inflater, parent, false)
            val inner = HomeServerStatusBinding.inflate(inflater, outer.root, true)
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
        (itemView as MaterialCardView).setCardBackgroundColor(
            color(if (running) com.google.android.material.R.attr.colorSecondaryContainer else com.google.android.material.R.attr.colorSurfaceContainerLow)
        )

        val summaryColor = color(if (running) R.attr.statusCardSummaryColor else com.google.android.material.R.attr.colorOnSurfaceVariant)
        binding.text1.setTextColor(summaryColor)
        binding.text2.setTextColor(summaryColor)

        binding.title.text = context.getString(
            if (running) R.string.home_status_service_is_running else R.string.home_status_service_not_running,
            context.getString(R.string.app_name)
        )
        binding.badge.setText(if (running) R.string.home_status_badge_on else R.string.home_status_badge_off)
        binding.badge.backgroundTintList = ColorStateList.valueOf(
            color(if (running) androidx.appcompat.R.attr.colorPrimary else com.google.android.material.R.attr.colorSurfaceContainerHighest)
        )
        binding.badge.setTextColor(
            color(if (running) com.google.android.material.R.attr.colorOnPrimary else com.google.android.material.R.attr.colorOnSurfaceVariant)
        )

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
            context.getString(R.string.home_status_stopped_summary)
        }

        val log = BootLog.entries()
        val bootStart = log.lastOrNull()?.takeIf { running && it.event == BootLog.Event.STARTED && log.first().event == BootLog.Event.BOOT }
        binding.text2.isVisible = bootStart != null
        if (bootStart != null) {
            binding.text2.text = context.getString(R.string.home_status_boot_started, DateFormat.getTimeFormat(context).format(bootStart.time))
        }

        binding.button1.isVisible = !running && canStart
        // Without root or Wireless debugging the device cannot start Tsuyu itself.
        binding.button2.isVisible = running && canStart &&
            (StartActions.isWirelessSupported() || EnvironmentUtils.isRooted())
        binding.button3.isVisible = running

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
