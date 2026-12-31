package moe.shizuku.manager.model

import moe.shizuku.manager.utils.ShizukuStateMachine

data class ServiceStatus(
        val uid: Int = -1,
        /** The app version the service comes from. */
        val version: String = "",
        val seContext: String? = null,
        val permission: Boolean = false
) {
    val isRunning: Boolean
        get() = uid != -1 && ShizukuStateMachine.isRunning()
}