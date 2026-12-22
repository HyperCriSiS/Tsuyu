package moe.shizuku.manager.home

import kotlinx.coroutines.CoroutineScope
import moe.shizuku.manager.R
import moe.shizuku.manager.management.AppsCache
import moe.shizuku.manager.management.AppsViewModel
import moe.shizuku.manager.utils.EnvironmentUtils
import moe.shizuku.manager.utils.UserHandleCompat
import rikka.recyclerview.IdBasedRecyclerViewAdapter
import rikka.recyclerview.IndexCreatorPool

/** The cards of the status, log or tools tab, picked by [page]. Each tab has its own list and adapter. */
class HomeAdapter(
    private val homeModel: HomeViewModel,
    private val appsModel: AppsViewModel,
    scope: CoroutineScope,
    private val page: Int,
) : IdBasedRecyclerViewAdapter(ArrayList()) {

    private val statusCreator = ServerStatusViewHolder.creator(scope)
    private val otherWaysCreator = OtherWaysViewHolder.creator(scope)
    private val checklistCreator = ChecklistViewHolder.creator(scope)
    private val appsCreator = HomeAppsViewHolder.creator { appsModel.load(true) }
    private val frozenCreator = FrozenAppsViewHolder.creator { appsModel.load() }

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
        private const val ID_APPS_CACHED = 10L
        private const val ID_FROZEN = 11L
    }

    override fun onCreateCreatorPool(): IndexCreatorPool {
        return IndexCreatorPool()
    }

    fun updateData() {
        val status = homeModel.serviceStatus.value?.data ?: return
        val running = status.isRunning

        clear()
        if (page == R.id.tab_log) {
            addItem(ActivityLogViewHolder.CREATOR, null, ID_BOOT_LOG)
        } else if (page == R.id.tab_tools) {
            if (status.permission) addItem(TerminalViewHolder.CREATOR, status, ID_TERMINAL)
            addItem(AutomationViewHolder.CREATOR, null, ID_AUTOMATION)
            if (running) addItem(frozenCreator, null, ID_FROZEN)
            addItem(StealthViewHolder.CREATOR, null, ID_STEALTH)
            addItem(LearnMoreViewHolder.CREATOR, null, ID_LEARN_MORE)
        } else {
            addItem(statusCreator, status, ID_STATUS)
            if (running && !status.permission) {
                addItem(AdbPermissionLimitedViewHolder.CREATOR, status, ID_ADB_PERMISSION_LIMITED)
            }
            if (!running && UserHandleCompat.myUserId() == 0) {
                addItem(checklistCreator, null, ID_CHECKLIST)
                // Without root or Wireless debugging, the start button already shows the adb command.
                if (StartActions.isWirelessSupported() || EnvironmentUtils.isRooted()) {
                    addItem(otherWaysCreator, null, ID_OTHER_WAYS)
                }
            }
            val apps = appsModel.packages.value?.data
            if (running && status.permission && apps != null) {
                addItem(appsCreator, apps, ID_APPS)
            } else if (!running) {
                AppsCache.load().takeIf { it.isNotEmpty() }?.let { addItem(CachedAppsViewHolder.CREATOR, it, ID_APPS_CACHED) }
            }
        }
        notifyDataSetChanged()
    }
}
