package rikka.shizuku.server;

import static android.app.ActivityManagerHidden.UID_OBSERVER_ACTIVE;
import static android.app.ActivityManagerHidden.UID_OBSERVER_CACHED;
import static android.app.ActivityManagerHidden.UID_OBSERVER_GONE;
import static android.app.ActivityManagerHidden.UID_OBSERVER_IDLE;

import android.app.ActivityManagerHidden;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.RemoteException;
import android.os.SystemClock;
import android.text.TextUtils;

import androidx.annotation.RequiresApi;

import java.util.ArrayList;
import java.util.List;

import kotlin.collections.ArraysKt;
import rikka.hidden.compat.ActivityManagerApis;
import rikka.hidden.compat.PackageManagerApis;
import rikka.shizuku.server.ops.PackageShim;
import rikka.shizuku.server.util.Android17Compat;
import rikka.hidden.compat.adapter.ProcessObserverAdapter;
import rikka.hidden.compat.adapter.UidObserverAdapter;
import rikka.shizuku.server.util.HandlerUtil;
import rikka.shizuku.server.util.Logger;

public class BinderSender {

    private static final Logger LOGGER = new Logger("BinderSender");

    private static final String PERMISSION_MANAGER = "moe.shizuku.manager.permission.MANAGER";
    private static final String PERMISSION = "moe.shizuku.manager.permission.API_V23";

    private static ShizukuService sShizukuService;

    private static class ProcessObserver extends ProcessObserverAdapter {

        private static final List<Integer> PID_LIST = new ArrayList<>();

        @Override
        public void onForegroundActivitiesChanged(int pid, int uid, boolean foregroundActivities) throws RemoteException {
            LOGGER.d("onForegroundActivitiesChanged: pid=%d, uid=%d, foregroundActivities=%s", pid, uid, foregroundActivities ? "true" : "false");

            synchronized (PID_LIST) {
                if (PID_LIST.contains(pid) || !foregroundActivities) {
                    return;
                }
                PID_LIST.add(pid);
            }

            sendBinder(uid, pid);
        }

        @Override
        public void onProcessDied(int pid, int uid) {
            LOGGER.d("onProcessDied: pid=%d, uid=%d", pid, uid);

            // Before Android 8 nothing tells of the end of the whole app. Its other processes keep what they have.
            if (Build.VERSION.SDK_INT < 26) sShizukuService.onAppEnded(uid);

            synchronized (PID_LIST) {
                int index = PID_LIST.indexOf(pid);
                if (index != -1) {
                    PID_LIST.remove(index);
                }
            }
        }

        @Override
        public void onProcessStateChanged(int pid, int uid, int procState) throws RemoteException {
            LOGGER.d("onProcessStateChanged: pid=%d, uid=%d, procState=%d", pid, uid, procState);

            synchronized (PID_LIST) {
                if (PID_LIST.contains(pid)) {
                    return;
                }
                PID_LIST.add(pid);
            }

            sendBinder(uid, pid);
        }
    }

    @RequiresApi(api = Build.VERSION_CODES.N)
    private static class UidObserver extends UidObserverAdapter {

        private static final List<Integer> UID_LIST = new ArrayList<>();

        @Override
        public void onUidActive(int uid) throws RemoteException {
            LOGGER.d("onUidCachedChanged: uid=%d", uid);

            uidStarts(uid);
        }

        @Override
        public void onUidCachedChanged(int uid, boolean cached) throws RemoteException {
            LOGGER.d("onUidCachedChanged: uid=%d, cached=%s", uid, Boolean.toString(cached));

            if (!cached) {
                uidStarts(uid);
            }
        }

        @Override
        public void onUidIdle(int uid, boolean disabled) throws RemoteException {
            LOGGER.d("onUidIdle: uid=%d, disabled=%s", uid, Boolean.toString(disabled));

            uidStarts(uid);
        }

        @Override
        public void onUidGone(int uid, boolean disabled) throws RemoteException {
            LOGGER.d("onUidGone: uid=%d, disabled=%s", uid, Boolean.toString(disabled));

            uidGone(uid);
            sShizukuService.checkApksSoon();
            sShizukuService.onAppEnded(uid);
        }

        static boolean isActive(int uid) {
            synchronized (UID_LIST) {
                return UID_LIST.contains(uid);
            }
        }

        private void uidStarts(int uid) throws RemoteException {
            synchronized (UID_LIST) {
                if (UID_LIST.contains(uid)) {
                    LOGGER.v("Uid %d already starts", uid);
                    return;
                }
                UID_LIST.add(uid);
                LOGGER.v("Uid %d starts", uid);
            }

            sendBinder(uid, -1);
        }

        private void uidGone(int uid) {
            synchronized (UID_LIST) {
                int index = UID_LIST.indexOf(uid);
                if (index != -1) {
                    UID_LIST.remove(index);
                    LOGGER.v("Uid %d dead", uid);
                }
            }
        }
    }

    /**
     * Notes an app that ran before this server. Else the first the observer hears of it can be its end, which then
     * passes for a start, and the call that follows starts the app again.
     */
    static void runsAlready(int uid) {
        // Before Android 8 nothing would tell of its end.
        if (Build.VERSION.SDK_INT < 26) return;
        synchronized (UidObserver.UID_LIST) {
            if (!UidObserver.UID_LIST.contains(uid)) UidObserver.UID_LIST.add(uid);
        }
    }

    /**
     * Whether the call has to wait for an update of the app, and then comes later. Stopping an app for its update looks
     * like a start from here. The call would start it in the middle of the update, and then Android can fail to start
     * it for the news of the update, or at all until it is opened.
     *
     * @param wasInstalling the same as of the last look. The system stops the app once more after the install.
     */
    private static boolean waitsForUpdate(int uid, int pid, String packageName, int userId, boolean wasInstalling) {
        boolean installing = PackageShim.isBeingInstalled(packageName, userId);
        long delay = BinderSendRetry.UPDATE_MS;
        if (!installing && !wasInstalling) {
            // Read after the check: an update that ended in between shows here.
            PackageInfo pi = Android17Compat.getPackageInfo(packageName, 0, userId);
            delay = pi == null ? 0 : BinderSendRetry.updateDelay(System.currentTimeMillis(), pi.firstInstallTime, pi.lastUpdateTime);
        }
        if (delay == 0) return false;
        HandlerUtil.getMainHandler().postDelayed(() -> sendBinder(uid, pid, true, installing), delay);
        return true;
    }

    private static void sendBinder(int uid, int pid) {
        sendBinder(uid, pid, false, false);
    }

    /** @param waited for an update of the app, after which it need not run anymore */
    private static void sendBinder(int uid, int pid, boolean waited, boolean wasInstalling) {
        long asked = SystemClock.elapsedRealtime();
        // The system tells of all apps in a row, so one that hangs would keep the others from being heard of.
        AppCalls.run(uid, () -> {
            try {
                // Behind a call to a process that hung, which may have been ended for that.
                boolean late = SystemClock.elapsedRealtime() - asked > 1000;
                sendBinderNow(uid, pid, waited || late, wasInstalling);
            } catch (Exception e) {
                LOGGER.w(e, "sendBinder to uid %d", uid);
            }
        });
    }

    private static void sendBinderNow(int uid, int pid, boolean waited, boolean wasInstalling) throws RemoteException {
        List<String> packages = PackageManagerApis.getPackagesForUidNoThrow(uid);
        if (packages.isEmpty())
            return;

        LOGGER.d("sendBinder to uid %d: packages=%s", uid, TextUtils.join(", ", packages));

        int userId = uid / 100000;
        for (String packageName : packages) {
            PackageInfo pi = Android17Compat.getPackageInfo(packageName, PackageManager.GET_PERMISSIONS, userId);
            if (pi == null || pi.requestedPermissions == null)
                continue;

            if (ArraysKt.contains(pi.requestedPermissions, PERMISSION_MANAGER)) {
                boolean granted;
                if (pid == -1)
                    try {
                        granted = Android17Compat.checkPermission(PERMISSION_MANAGER, uid) == PackageManager.PERMISSION_GRANTED;
                    } catch (RuntimeException e) {
                        // An unknown answer sends no binder, as a denial does.
                        granted = false;
                    }
                else
                    granted = ActivityManagerApis.checkPermission(PERMISSION_MANAGER, pid, uid) == PackageManager.PERMISSION_GRANTED;

                if (granted) {
                    if (!waitsForUpdate(uid, pid, packageName, userId, wasInstalling)) {
                        sShizukuService.sendBinderToManager(userId, 1);
                    }
                    return;
                }
            } else if (ArraysKt.contains(pi.requestedPermissions, PERMISSION)) {
                // A process that is just starting is not among the running ones yet, but its uid is active.
                if (!waitsForUpdate(uid, pid, packageName, userId, wasInstalling) && (!waited || UidObserver.isActive(uid)
                        || RunningPackages.contains(RunningPackages.get(), packageName, userId))) {
                    ShizukuService.sendBinderToUserApp(sShizukuService, packageName, userId);
                }
                return;
            }
        }
    }

    public static void register(ShizukuService shizukuService) {
        sShizukuService = shizukuService;

        try {
            ActivityManagerApis.registerProcessObserver(new ProcessObserver());
        } catch (Throwable tr) {
            LOGGER.e(tr, "registerProcessObserver");
        }

        if (Build.VERSION.SDK_INT >= 26) {
            int flags = UID_OBSERVER_GONE | UID_OBSERVER_IDLE | UID_OBSERVER_ACTIVE;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
                flags |= UID_OBSERVER_CACHED;
            }
            try {
                ActivityManagerApis.registerUidObserver(new UidObserver(), flags,
                        ActivityManagerHidden.PROCESS_STATE_UNKNOWN,
                        null);
            } catch (Throwable tr) {
                LOGGER.e(tr, "registerUidObserver");
            }
        }
    }
}
