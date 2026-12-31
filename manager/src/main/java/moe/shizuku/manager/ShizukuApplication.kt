package moe.shizuku.manager

import moe.shizuku.manager.utils.UserHandleCompat
import androidx.work.WorkManager
import moe.shizuku.manager.utils.ActivityLog
import android.app.Application
import android.content.ComponentName
import android.content.Context
import android.content.res.Configuration
import android.os.Build
import android.os.Looper
import android.os.UserManager
import android.util.Log
import androidx.appcompat.app.AppCompatDelegate
import com.topjohnwu.superuser.Shell
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import moe.shizuku.manager.ktx.logd
import moe.shizuku.manager.ktx.setComponentEnabled
import moe.shizuku.manager.receiver.BootReminderReceiver
import moe.shizuku.manager.receiver.WatchdogReturnReceiver
import moe.shizuku.manager.service.WatchdogService
import moe.shizuku.manager.utils.AppLanguage
import moe.shizuku.manager.utils.Backup
import moe.shizuku.manager.utils.DeathCause
import moe.shizuku.manager.utils.ShizukuStateMachine
import moe.shizuku.manager.utils.TrustedWifi
import moe.shizuku.manager.utils.UsageInsight
import moe.shizuku.manager.utils.UsbDefault
import moe.shizuku.manager.worker.BackupWorker
import moe.shizuku.manager.worker.UpdateCheckWorker
import org.lsposed.hiddenapibypass.HiddenApiBypass
import rikka.core.util.BuildUtils.atLeast30
import rikka.material.app.LocaleDelegate
import rikka.shizuku.Shizuku

class ShizukuApplication : Application(), androidx.work.Configuration.Provider {

    companion object {

        init {
            logd("ShizukuApplication", "init")

            Shell.setDefaultBuilder(Shell.Builder.create().setFlags(Shell.FLAG_REDIRECT_STDERR))
            if (Build.VERSION.SDK_INT >= 28) {
                HiddenApiBypass.setHiddenApiExemptions("")
            }
            if (atLeast30) {
                System.loadLibrary("adb")
            }
        }

        lateinit var application: ShizukuApplication
            private set

        lateinit var appContext: Context
            private set

        private val ready = CountDownLatch(1)

        /**
         * Android lets others call the provider while the app still starts, and then its settings are not there yet.
         * Not for the main thread, which does the start.
         */
        fun awaitReady() {
            if (Looper.myLooper() != Looper.getMainLooper()) ready.await(5, TimeUnit.SECONDS)
        }
    }

    private fun init(context: Context) {
        ShizukuSettings.initialize(context)
        // Before anything reads the settings, or writes them because a server is there.
        ShizukuSettings.forgetOtherInstallation(context)
        ShizukuSettings.migrateAutomationIntents(context)
        BootReminderReceiver.sync(context)
        runCatching { ActivityLog.onAppStart(context.packageManager.getPackageInfo(context.packageName, 0).versionName ?: "") }
        AppLanguage.init(context)
        LocaleDelegate.defaultLocale = ShizukuSettings.getLocale()
        AppCompatDelegate.setDefaultNightMode(ShizukuSettings.getNightMode())

        DeathCause.watch(context)
        // Wireless debugging is one switch for all users, and the main user decides about it.
        val mainUser = UserHandleCompat.myUserId() == 0
        if (mainUser) {
            TrustedWifi.updateWatch(context)
            TrustedWifi.afterLostSearch(context)
        }
        Shizuku.addBinderReceivedListenerSticky { UsageInsight.pushOptions() }
        // A restart in the background reads this mode, so it is saved here and not only while the home screen is open.
        Shizuku.addBinderReceivedListenerSticky {
            runCatching {
                val root = Shizuku.getUid() == 0
                // Started anew from a computer, for example.
                if (!root) ShizukuSettings.setServerOverAdbRoot(false)
                ShizukuSettings.setLastLaunchMode(if (root && !ShizukuSettings.isServerOverAdbRoot()) ShizukuSettings.LaunchMethod.ROOT else ShizukuSettings.LaunchMethod.ADB)
            }
        }
        if (mainUser) Shizuku.addBinderReceivedListenerSticky { TrustedWifi.check(context) }
        // The setting comes back on some devices, so it is read again with every server.
        Shizuku.addBinderReceivedListenerSticky { thread { UsbDefault.refresh() } }
        // Loads the state machine: its binder listener replaces a server that an app update left behind.
        ShizukuStateMachine.get()
        // What the usage indicator shows is stale without the server and when this process starts anew.
        Shizuku.addBinderDeadListener { UsageInsight.showIndicator(emptyList()) }
        UsageInsight.showIndicator(emptyList())

        if (mainUser) WatchdogReturnReceiver.check(context)
        if(ShizukuSettings.getWatchdog()) WatchdogService.start(context)
        // Looks after its work at each start of the app.
        runCatching { WorkManager.getInstance(context) }
        // A reinstall or a restore of the settings brings the intervals back, but not their scheduled work.
        if (Backup.intervalDays() > 0) runCatching {
            Backup.stopWithoutFolder(context)
            BackupWorker.schedule(context)
        }
        if (UpdateCheckWorker.isEnabled()) runCatching { UpdateCheckWorker.schedule(context) }
    }

    /**
     * WorkManager asks for this when it is first needed. The server can start this process before the user is unlocked,
     * where WorkManager cannot work, and the same process then goes on after that.
     */
    override val workManagerConfiguration: androidx.work.Configuration
        get() {
            check(getSystemService(UserManager::class.java).isUserUnlocked) { "locked" }
            return androidx.work.Configuration.Builder().build()
        }

    override fun onCreate() {
        super.onCreate()
        application = this
        appContext = applicationContext
        init(this)
        ready.countDown()
    }

    /** Android can change the language while the app runs, and the screens it then draws anew take theirs from here. */
    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        AppLanguage.init(this)
        LocaleDelegate.systemLocale = Locale.getDefault()
        LocaleDelegate.defaultLocale = ShizukuSettings.getLocale()
    }

}
