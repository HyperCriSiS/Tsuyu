package rikka.shizuku.server;

import android.content.pm.PackageInfo;
import android.os.Build;
import android.os.SystemClock;
import android.util.ArrayMap;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import moe.shizuku.starter.ServiceStarter;
import rikka.shizuku.server.util.Android17Compat;
import rikka.shizuku.server.util.HandlerUtil;
import rikka.shizuku.server.util.UsersCompat;

public class ShizukuUserServiceManager extends UserServiceManager {

    // Time a removed user service gets to run its own destroy() before its processes are killed:
    // long when the client removed it, short when the app lost its grant or was uninstalled
    private static final long KILL_DELAY_MILLIS = 10000;
    private static final long URGENT_KILL_DELAY_MILLIS = 3000;

    // Set on the thread that removes records because of a lost grant or a removed package
    private final ThreadLocal<Boolean> urgent = new ThreadLocal<>();

    private final Map<UserServiceRecord, ApkChangedListener> apkChangedListeners = new ArrayMap<>();
    // Owning uid of every live record
    private final Map<UserServiceRecord, Integer> recordUids = Collections.synchronizedMap(new ArrayMap<>());
    // The app chooses how many services it has, so the log gets one failure per interval.
    private final BlockedRequests failures = new BlockedRequests();

    public ShizukuUserServiceManager() {
        super();
        // Nothing is registered yet, so every user service process still running was left by a previous server
        UserServiceProcesses.kill(ShizukuService.MANAGER_APPLICATION_ID, null);
    }

    public boolean hasUserServices() {
        return !recordUids.isEmpty();
    }

    public boolean hasUserServices(int uid) {
        return recordUids.containsValue(uid);
    }

    /**
     * Removes all user services started by the given uid, also when none of its processes is attached.
     */
    public void removeUserServicesForUid(int uid) {
        List<UserServiceRecord> records = new ArrayList<>();
        synchronized (recordUids) {
            for (Map.Entry<UserServiceRecord, Integer> entry : recordUids.entrySet()) {
                if (entry.getValue() == uid) {
                    records.add(entry.getKey());
                }
            }
        }
        removeUrgently(() -> {
            for (UserServiceRecord record : records) {
                LOGGER.i("Remove user service %s for uid %d", record.id, uid);
                record.removeSelf();
            }
        });
    }

    /** Of apps that are gone for their user only, or with it. The APK stays for the others, so nothing else tells. */
    public void removeUserServicesOfRemovedApps() {
        Set<Integer> uids;
        synchronized (recordUids) {
            uids = new HashSet<>(recordUids.values());
        }
        for (int uid : uids) {
            if (RemovedApps.isGone(uid)) {
                removeUserServicesForUid(uid);
            }
        }
    }

    // Called when the package lost its grant
    @Override
    public void removeUserServicesForPackage(String packageName, int userId) {
        removeUrgently(() -> super.removeUserServicesForPackage(packageName, userId));
    }

    private void removeUrgently(Runnable removal) {
        urgent.set(true);
        try {
            removal.run();
        } finally {
            urgent.remove();
        }
    }

    @Override
    public String getUserServiceStartCmd(
            UserServiceRecord record, String key, String token, String packageName,
            String classname, String processNameSuffix, int callingUid, boolean use32Bits, boolean debug) {

        String appProcess = "/system/bin/app_process";
        if (use32Bits && new File("/system/bin/app_process32").exists()) {
            appProcess = "/system/bin/app_process32";
        }
        String managerApk = ShizukuService.getManagerApplicationInfo().sourceDir;
        if (ServiceStarter.needsShortCommand(Build.MANUFACTURER, Build.VERSION.SDK_INT)) {
            return ServiceStarter.shortCommandForUserService(appProcess, managerApk, ShizukuService.MANAGER_APPLICATION_ID,
                    record.id, token, packageName, classname, processNameSuffix, callingUid, debug);
        }
        return ServiceStarter.commandForUserService(appProcess, managerApk, ShizukuService.MANAGER_APPLICATION_ID,
                record.id, token, packageName, classname, processNameSuffix, callingUid, debug);
    }

    @Override
    public void onUserServiceStartFailed(PackageInfo packageInfo) {
        if (failures.report(packageInfo.applicationInfo.uid, SystemClock.elapsedRealtime())) {
            ShizukuService.reportToManager(ServerConstants.EXTRA_SERVICE_FAILED, packageInfo.packageName);
        }
    }

    @Override
    public void onUserServiceRecordCreated(UserServiceRecord record, PackageInfo packageInfo) {
        super.onUserServiceRecordCreated(record, packageInfo);
        recordUids.put(record, packageInfo.applicationInfo.uid);

        String packageName = packageInfo.packageName;
        ApkChangedListener listener = new ApkChangedListener() {
            @Override
            public void onApkChanged() {
                String newSourceDir = null;

                for (int userId : UsersCompat.getUserIds()) {
                    PackageInfo pi = Android17Compat.getPackageInfo(packageName, 0, userId);
                    if (pi != null && pi.applicationInfo != null && pi.applicationInfo.sourceDir != null) {
                        newSourceDir = pi.applicationInfo.sourceDir;
                        break;
                    }
                }

                if (newSourceDir == null) {
                    LOGGER.v("remove record %s because package %s has been removed", record.id, packageName);
                    removeUrgently(record::removeSelf);
                } else {
                    LOGGER.v("update apk listener for record %s since package %s is upgrading", record.id, packageName);
                    ApkChangedObservers.stop(this);
                    ApkChangedObservers.start(newSourceDir, this);
                }
            }
        };

        ApkChangedObservers.start(packageInfo.applicationInfo.sourceDir, listener);
        apkChangedListeners.put(record, listener);
    }

    @Override
    public void onUserServiceRecordRemoved(UserServiceRecord record) {
        super.onUserServiceRecordRemoved(record);
        recordUids.remove(record);
        // The record has asked the service to destroy itself. A service that ignores this, hangs
        // or has not attached yet would keep running with the server's rights, so kill what is left.
        String id = record.id;
        HandlerUtil.getMainHandler().postDelayed(
                () -> UserServiceProcesses.kill(ShizukuService.MANAGER_APPLICATION_ID, id),
                urgent.get() != null ? URGENT_KILL_DELAY_MILLIS : KILL_DELAY_MILLIS);
        ApkChangedListener listener = apkChangedListeners.get(record);
        if (listener != null) {
            ApkChangedObservers.stop(listener);
            apkChangedListeners.remove(record);
        }
    }
}
