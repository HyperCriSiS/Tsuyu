package moe.shizuku.manager

import android.os.Binder
import android.os.Bundle
import android.os.Process
import androidx.core.os.bundleOf
import kotlinx.coroutines.android.asCoroutineDispatcher
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import moe.shizuku.api.BinderContainer
import moe.shizuku.manager.utils.Logger.LOGGER
import moe.shizuku.manager.utils.ServerProof
import moe.shizuku.manager.utils.ShizukuStateMachine
import moe.shizuku.manager.utils.StartReason
import moe.shizuku.manager.utils.UsageInsight
import rikka.shizuku.Shizuku
import rikka.shizuku.ShizukuApiConstants.USER_SERVICE_ARG_TOKEN
import rikka.shizuku.ShizukuProvider
import rikka.shizuku.server.ServerConstants
import rikka.shizuku.server.ktx.workerHandler

class ShizukuManagerProvider : ShizukuProvider() {

    companion object {
        private const val EXTRA_BINDER = "moe.shizuku.privileged.api.intent.extra.BINDER"
        private const val METHOD_SEND_USER_SERVICE = "sendUserService"
    }

    override fun onCreate(): Boolean {
        disableAutomaticSuiInitialization()
        return super.onCreate()
    }

    private fun isServer(extras: Bundle): Boolean {
        val uid = Binder.getCallingUid()
        return (uid == Process.SHELL_UID || uid == Process.ROOT_UID) && UsageInsight.isFromServer(extras)
    }

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle? {
        if (extras == null) return null
        ShizukuApplication.awaitReady()

        if (method == ServerConstants.PROVIDER_METHOD_USAGE) {
            // Only the server, which runs as shell or root, reports what the apps do. Without an answer it tries again.
            if (!isServer(extras)) return null
            UsageInsight.onServerEvent(extras)
            return Bundle()
        }
        if (method == ServerConstants.PROVIDER_METHOD_IDLE_STOP) {
            if (isServer(extras) && ShizukuSettings.getIdleStop() > 0) {
                ShizukuStateMachine.onIdleStop(extras.getBoolean(ServerConstants.EXTRA_CANCELED))
            }
            return Bundle()
        }

        if (method == ShizukuProvider.METHOD_SEND_BINDER) {
            extras.classLoader = BinderContainer::class.java.classLoader
            val binder = extras.getParcelable<BinderContainer>(EXTRA_BINDER)?.binder ?: return null
            // No answer for a binder that is not the server. The server tries again without one.
            if (!ServerProof.accepts(context!!, binder, Binder.getCallingUid())) {
                LOGGER.w("sendBinder with a binder that is not the server")
                return null
            }
            StartReason.serverPid = Binder.getCallingPid()
        }

        return if (method == METHOD_SEND_USER_SERVICE) {
            try {
                extras.classLoader = BinderContainer::class.java.classLoader

                val token = extras.getString(USER_SERVICE_ARG_TOKEN) ?: return null
                val binder = extras.getParcelable<BinderContainer>(EXTRA_BINDER)?.binder ?: return null

                return runBlocking {
                    try {
                        withTimeout(5000) {
                            ShizukuStateMachine.asFlow().first { it == ShizukuStateMachine.State.RUNNING }
                            withContext(workerHandler.asCoroutineDispatcher()) {
                                try {
                                    val reply = Bundle()
                                    Shizuku.attachUserService(binder, bundleOf(USER_SERVICE_ARG_TOKEN to token))
                                    reply!!.putParcelable(EXTRA_BINDER, BinderContainer(Shizuku.getBinder()))
                                    reply
                                } catch (e: Throwable) {
                                    LOGGER.e(e, "attachUserService")
                                    null
                                }
                            }
                        }
                    } catch (e: TimeoutCancellationException) {
                        LOGGER.e(e, "Binder not received in 5s")
                        null
                    }
                }
            } catch (e: Throwable) {
                LOGGER.e(e, "sendUserService")
                null
            }
        } else {
            super.call(method, arg, extras)
        }
    }
}
