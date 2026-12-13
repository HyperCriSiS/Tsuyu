package moe.shizuku.manager.home

import kotlinx.coroutines.CoroutineScope
import moe.shizuku.manager.management.AppsViewModel
import moe.shizuku.manager.utils.EnvironmentUtils
import moe.shizuku.manager.utils.UserHandleCompat
import rikka.recyclerview.IdBasedRecyclerViewAdapter
import rikka.recyclerview.IndexCreatorPool

/** The cards of the status tab, or of the tools tab when [tools] is set. */
class HomeAdapter(
    private val homeModel: HomeViewModel,
    private val appsModel: AppsViewModel,
    scope: CoroutineScope,
    showAllApps: () -> Unit,
) : IdBasedRecyclerViewAdapter(ArrayList()) {

    private val statusCreator = ServerStatusViewHolder.creator(scope)
    private val otherWaysCreator = OtherWaysViewHolder.creator(scope)
    private val appsCreator = HomeAppsViewHolder.creator(showAllApps) { appsModel.load(true) }

    var tools = false
        set(value) {
            field = value
            updateData()
        }

    init {
        updateData()
        setHasStableIds(true)
    }

    companion object {
        private const val ID_STATUS = 0L
        private const val ID_APPS = 1L
        private const val ID_TERMINAL = 2L
        private const val ID_CHECKLIST = 3L
        private const val ID_OTHER_WAYS = 4L
        private const val ID_BOOT_LOG = 5L
        private const val ID_LEARN_MORE = 6L
        private const val ID_ADB_PERMISSION_LIMITED = 7L
        private const val ID_AUTOMATION = 8L
        private const val ID_STEALTH = 9L
    }

    override fun onCreateCreatorPool(): IndexCreatorPool {
        return IndexCreatorPool()
    }

    fun updateData() {
        val status = homeModel.serviceStatus.value?.data ?: return
        val running = status.isRunning

        clear()
        if (tools) {
            if (status.permission) addItem(TerminalViewHolder.CREATOR, status, ID_TERMINAL)
            addItem(AutomationViewHolder.CREATOR, null, ID_AUTOMATION)
            addItem(BootLogViewHolder.CREATOR, null, ID_BOOT_LOG)
            addItem(StealthViewHolder.CREATOR, null, ID_STEALTH)
            addItem(LearnMoreViewHolder.CREATOR, null, ID_LEARN_MORE)
        } else {
            addItem(statusCreator, status, ID_STATUS)
            if (running && !status.permission) {
                addItem(AdbPermissionLimitedViewHolder.CREATOR, status, ID_ADB_PERMISSION_LIMITED)
            }
            if (!running && UserHandleCompat.myUserId() == 0) {
                addItem(ChecklistViewHolder.CREATOR, null, ID_CHECKLIST)
                // Without root or Wireless debugging, the start button already shows the adb command.
                if (StartActions.isWirelessSupported() || EnvironmentUtils.isRooted()) {
                    addItem(otherWaysCreator, null, ID_OTHER_WAYS)
                }
            }
            val apps = appsModel.packages.value?.data
            if (running && status.permission && apps != null) {
                addItem(appsCreator, apps, ID_APPS)
            }
        }
        notifyDataSetChanged()
    }
}
