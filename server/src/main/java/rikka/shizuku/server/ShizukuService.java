package rikka.shizuku.server;

import android.annotation.SuppressLint;
import static android.Manifest.permission.WRITE_SECURE_SETTINGS;
import static rikka.shizuku.ShizukuApiConstants.ATTACH_APPLICATION_API_VERSION;
import static rikka.shizuku.ShizukuApiConstants.ATTACH_APPLICATION_PACKAGE_NAME;
import static rikka.shizuku.ShizukuApiConstants.BIND_APPLICATION_PERMISSION_GRANTED;
import static rikka.shizuku.ShizukuApiConstants.BIND_APPLICATION_SERVER_BINDER;
import static rikka.shizuku.ShizukuApiConstants.BIND_APPLICATION_SERVER_PATCH_VERSION;
import static rikka.shizuku.ShizukuApiConstants.BIND_APPLICATION_SERVER_SECONTEXT;
import static rikka.shizuku.ShizukuApiConstants.BIND_APPLICATION_SERVER_UID;
import static rikka.shizuku.ShizukuApiConstants.BIND_APPLICATION_SERVER_VERSION;
import static rikka.shizuku.ShizukuApiConstants.BIND_APPLICATION_SHOULD_SHOW_REQUEST_PERMISSION_RATIONALE;
import static rikka.shizuku.ShizukuApiConstants.REQUEST_PERMISSION_REPLY_ALLOWED;
import static rikka.shizuku.ShizukuApiConstants.REQUEST_PERMISSION_REPLY_IS_ONETIME;
import static rikka.shizuku.server.ServerConstants.PERMISSION;

import android.content.Context;
import android.content.IContentProvider;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.UserInfo;
import android.ddm.DdmHandleAppName;
import android.os.Binder;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.Parcel;
import android.os.RemoteException;
import android.os.ServiceManager;
import android.os.SystemClock;
import android.system.ErrnoException;
import android.system.Os;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.io.File;
import java.io.IOException;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import kotlin.collections.ArraysKt;
import moe.shizuku.api.BinderContainer;
import moe.shizuku.common.util.BuildUtils;
import moe.shizuku.common.util.OsUtils;
import moe.shizuku.server.IShizukuApplication;
import rikka.hidden.compat.ActivityManagerApis;
import rikka.hidden.compat.DeviceIdleControllerApis;
import rikka.hidden.compat.PackageManagerApis;
import rikka.shizuku.server.util.Android17Compat;
import rikka.hidden.compat.UserManagerApis;
import rikka.parcelablelist.ParcelableListSlice;
import rikka.rish.RishConfig;
import rikka.shizuku.ShizukuApiConstants;
import rikka.shizuku.TsuyuConstants;
import rikka.shizuku.server.api.IContentProviderUtils;
import rikka.shizuku.server.ktx.HandlerKt;
import rikka.shizuku.server.ops.ProcessShim;
import rikka.shizuku.server.ops.ProviderShim;
import rikka.shizuku.server.util.HandlerUtil;
import rikka.shizuku.server.util.InstalledPackagesCompat;
import rikka.shizuku.server.util.UserHandleCompat;
import rikka.shizuku.server.util.UsersCompat;

public class ShizukuService extends Service<ShizukuUserServiceManager, ShizukuClientManager, ShizukuConfigManager> {

    public static final String MANAGER_APPLICATION_ID;

    static {
        String packageName = null;
        try {
            String apk = System.getenv("CLASSPATH");

            int lastSlash = apk.lastIndexOf(File.separatorChar);
            String parentDir = apk.substring(0, lastSlash);

            int secondLastSlash = parentDir.lastIndexOf(File.separatorChar);
            String dirName = parentDir.substring(secondLastSlash + 1);

            int dash = dirName.indexOf('-');
            if (dash > 0) {
                packageName = dirName.substring(0, dash);
            } else {
                packageName = dirName;
            }

            LOGGER.i("Manager package name is " + packageName);
        } catch (Throwable tr) {
            LOGGER.w("Couldn't get manager package name from CLASSPATH", tr);
        }
        MANAGER_APPLICATION_ID = packageName;
    }


    public static void main(String[] args) {
        DdmHandleAppName.setAppName("shizuku_server", 0);
        RishConfig.setLibraryPath(System.getProperty("shizuku.library.path"));
        allowMoreCalls();

        Looper.prepareMainLooper();
        new ShizukuService();
        Looper.loop();
    }

    /**
     * An app that waits for a command holds a thread until the command ends, and with the 16 that Android allows a few
     * apps can take them all. Then nobody gets an answer anymore. Android adds a thread only while all others are busy.
     */
    private static void allowMoreCalls() {
        try {
            Class.forName("com.android.internal.os.BinderInternal").getMethod("setMaxThreads", int.class).invoke(null, 64);
        } catch (Throwable tr) {
            LOGGER.w(tr, "setMaxThreads");
        }
    }

    private static void waitSystemService(String name) {
        while (ServiceManager.getService(name) == null) {
            try {
                LOGGER.i("service " + name + " is not started, wait 1s.");
                Thread.sleep(1000);
            } catch (InterruptedException e) {
                LOGGER.w(e.getMessage(), e);
            }
        }
    }

    public static ApplicationInfo getManagerApplicationInfo() {
        return Android17Compat.getApplicationInfo(MANAGER_APPLICATION_ID, 0, 0);
    }

    @SuppressWarnings({"FieldCanBeLocal"})
    private final Handler mainHandler = new Handler(Looper.myLooper());
    //private final Context systemContext = HiddenApiBridge.getSystemContext();
    private final ShizukuClientManager clientManager;
    private final ShizukuConfigManager configManager;
    private final int managerAppId;
    private final UsageLog usageLog = new UsageLog();
    private final BlockedRequests blockedRequests = new BlockedRequests();
    /** See {@link ServerConstants#EXTRA_CALL_TOKEN}. */
    private static final long CALL_TOKEN = new SecureRandom().nextLong() | 1;
    private volatile int usageOptions;
    private volatile int revokeUnusedDays;
    private final long startTime = SystemClock.elapsedRealtime();

    public ShizukuService() {
        super();

        HandlerUtil.setMainHandler(mainHandler);

        LOGGER.i("starting server...");

        waitSystemService("package");
        waitSystemService(Context.ACTIVITY_SERVICE);
        waitSystemService(Context.USER_SERVICE);
        waitSystemService(Context.APP_OPS_SERVICE);

        ApplicationInfo ai = getManagerApplicationInfo();
        if (ai == null) {
            System.exit(ServerConstants.MANAGER_APP_NOT_FOUND);
        }

        assert ai != null;
        managerAppId = ai.uid;

        configManager = getConfigManager();
        clientManager = getClientManager();
        // The other options arrive with the manager. This one must hold before the first request does.
        if (configManager.getBlockRequests()) {
            usageOptions = ServerConstants.USAGE_OPTION_BLOCK_REQUESTS;
        }

        ApkChangedObservers.start(ai.sourceDir, new ApkChangedListener() {
            @Override
            public void onApkChanged() {
                ApplicationInfo now = getManagerApplicationInfo();
                // Another UID is a new installation: this server would refuse it and keep trusting the old UID.
                if (now == null || now.uid != managerAppId) {
                    LOGGER.w("manager app is uninstalled in user 0, exiting...");
                    System.exit(ServerConstants.MANAGER_APP_NOT_FOUND);
                }
                ApkChangedObservers.stop(this);
                ApkChangedObservers.start(now.sourceDir, this);
            }
        });

        BinderSender.register(this);
        startAnewWithSystem();

        // For the timed grants the last server left.
        mainHandler.post(timedGrantsCheck);
        mainHandler.post(() -> {
            sendBinderToManager();
            sendBinderToClient();
        });
    }

    /**
     * The system can restart without the device. This process then goes on, but the new system does not know it, and it
     * talks to the old one. So it starts its successor, which ends it, as after an update.
     */
    private static void startAnewWithSystem() {
        IBinder system = ServiceManager.getService(Context.ACTIVITY_SERVICE);
        IBinder.DeathRecipient onDeath = () -> new Thread(() -> {
            LOGGER.w("the system restarts");
            ApplicationInfo ai;
            int waited = 0;
            do {
                // Also when the device shuts down, where nothing comes back and this process ends.
                SystemClock.sleep(1000);
                IBinder activity = ServiceManager.getService(Context.ACTIVITY_SERVICE);
                IBinder packages = ServiceManager.getService("package");
                ai = activity == null || packages == null || !activity.isBinderAlive() || !packages.isBinderAlive()
                        ? null : getManagerApplicationInfo();
                // Before the first app runs, the system refuses to pass on the binder, and all apps seem to run. Some
                // systems never tell which ones do.
            } while (ai == null || RunningPackages.get() == null && ++waited < 60);
            try {
                // Without output: this process, which would read it, ends in the middle.
                new ProcessBuilder("sh", "-c", "exec \"$0\" \"$1\" >/dev/null 2>&1",
                        ai.nativeLibraryDir + "/libshizuku.so", "--apk=" + ai.sourceDir).start();
            } catch (IOException e) {
                LOGGER.e(e, "start after a restart of the system");
            }
        }).start();
        try {
            system.linkToDeath(onDeath, 0);
        } catch (RemoteException e) {
            onDeath.binderDied();
        }
    }

    private static final long APK_CHECK_DELAY_MS = 3_000;
    private final Runnable apkCheck = ApkChangedObservers::check;

    /** Once for several apps that end together, and after the system has put the files in place. */
    void checkApksSoon() {
        mainHandler.removeCallbacks(apkCheck);
        mainHandler.postDelayed(apkCheck, APK_CHECK_DELAY_MS);
    }

    /** Android ends an app it uninstalls or takes the permission from, so this is when either shows. */
    void onAppEnded(int uid) {
        Handler handler = HandlerKt.getWorkerHandler();
        handler.post(() -> clientManager.onAppEnded(uid, pid -> isProcessOf(pid, uid)));
        handler.postDelayed(() -> {
            // Again, because Android can tell of the end a moment before the process is gone.
            clientManager.onAppEnded(uid, pid -> isProcessOf(pid, uid));
            if (configManager.peek(uid) == null && !getUserServiceManager().hasUserServices(uid)) return;
            if (RemovedApps.isGone(uid)) {
                // An app that is being updated ends too. Its access must not get lost if it is missing for a moment.
                handler.postDelayed(() -> checkApp(uid), APK_CHECK_DELAY_MS);
            } else {
                checkRuntimePermission(uid);
            }
        }, APK_CHECK_DELAY_MS);
    }

    private static boolean isProcessOf(int pid, int uid) {
        try {
            return Os.stat("/proc/" + pid).st_uid == uid;
        } catch (ErrnoException e) {
            return false;
        }
    }

    /** Drops what is left of an app that was uninstalled, or that lost the permission in the settings of Android. */
    private void checkApp(int uid) {
        // In a profile the app gets the same UID when it is installed again, but it is a new one then.
        if (RemovedApps.isGone(uid)) {
            LOGGER.i("remove config for uid %d since it has gone", uid);
            configManager.remove(uid);
            usageLog.remove(uid);
            endUse(uid);
        } else {
            checkRuntimePermission(uid);
        }
    }

    @Override
    public ShizukuUserServiceManager onCreateUserServiceManager() {
        return new ShizukuUserServiceManager();
    }

    @Override
    public ShizukuClientManager onCreateClientManager() {
        return new ShizukuClientManager(getConfigManager(), this::endUse);
    }

    @Override
    public ShizukuConfigManager onCreateConfigManager() {
        return new ShizukuConfigManager();
    }

    @Override
    public boolean checkCallerManagerPermission(String func, int callingUid, int callingPid) {
        return UserHandleCompat.getAppId(callingUid) == managerAppId;
    }

    /** Whether the caller is the manager and may see and change the access of this UID. */
    private boolean isManagerFor(int uid) {
        int caller = Binder.getCallingUid();
        return UserHandleCompat.getAppId(caller) == managerAppId && Scopes.managerMayManage(caller, uid);
    }

    /** After {@link #enforceManagerPermission}, once it is known which app the call is about. */
    private void enforceManagerFor(String func, int uid) {
        if (Binder.getCallingPid() != android.os.Process.myPid() && !isManagerFor(uid)) {
            throw new SecurityException("Permission Denial: " + func + " for an app of another user");
        }
    }

    @Override
    public boolean checkCallerPermission(String func, int callingUid, int callingPid, @Nullable ClientRecord clientRecord) {
        if (UserHandleCompat.getAppId(callingUid) == managerAppId) {
            return true;
        }
        // A legacy client has no record. Its runtime permission alone is no grant: it can be given elsewhere.
        if (clientRecord == null) {
            ShizukuConfig.PackageEntry entry = configManager.find(callingUid);
            return entry != null && entry.isAllowed();
        }
        return false;
    }

    @Override
    public void exit() {
        enforceManagerPermission("exit");
        // The service is the one of the main user.
        enforceManagerFor("exit", 0);
        LOGGER.i("exit");
        configManager.flush();
        System.exit(0);
    }

    @Override
    public void attachUserService(IBinder binder, Bundle options) {
        enforceManagerPermission("func");

        super.attachUserService(binder, options);
    }

    @Override
    public void attachApplication(IShizukuApplication application, Bundle args) {
        if (application == null || args == null) {
            return;
        }

        String requestPackageName = args.getString(ATTACH_APPLICATION_PACKAGE_NAME);
        if (requestPackageName == null) {
            return;
        }
        int apiVersion = args.getInt(ATTACH_APPLICATION_API_VERSION, -1);

        int callingPid = Binder.getCallingPid();
        int callingUid = Binder.getCallingUid();
        boolean isManager;
        ClientRecord clientRecord = null;

        List<String> packages = PackageManagerApis.getPackagesForUidNoThrow(callingUid);
        if (!packages.contains(requestPackageName)) {
            LOGGER.w("Request package " + requestPackageName + "does not belong to uid " + callingUid);
            throw new SecurityException("Request package " + requestPackageName + "does not belong to uid " + callingUid);
        }

        isManager = MANAGER_APPLICATION_ID.equals(requestPackageName);
        if (!isManager) {
            checkRuntimePermission(callingUid);
        }

        // Looked up under the lock too: two calls of one process must not both add a record.
        synchronized (this) {
            clientRecord = clientManager.findClient(callingUid, callingPid);
            if (clientRecord == null) {
                clientRecord = clientManager.addClient(callingUid, callingPid, application, requestPackageName, apiVersion);
            }
        }
        if (clientRecord == null) {
            LOGGER.w("Add client failed");
            return;
        }

        LOGGER.d("attachApplication: %s %d %d", requestPackageName, callingUid, callingPid);

        int replyServerVersion = ShizukuApiConstants.SERVER_VERSION;
        if (apiVersion == -1) {
            // ShizukuBinderWrapper has adapted API v13 in dev.rikka.shizuku:api 12.2.0, however
            // attachApplication in 12.2.0 is still old, so that server treat the client as pre 13.
            // This finally cause transactRemote fails.
            // So we can pass 12 here to pretend we are v12 server.
            replyServerVersion = 12;
        }

        Bundle reply = new Bundle();
        reply.putInt(BIND_APPLICATION_SERVER_UID, OsUtils.getUid());
        reply.putInt(BIND_APPLICATION_SERVER_VERSION, replyServerVersion);
        reply.putString(BIND_APPLICATION_SERVER_SECONTEXT, OsUtils.getSELinuxContext());
        reply.putInt(BIND_APPLICATION_SERVER_PATCH_VERSION, ShizukuApiConstants.SERVER_PATCH_VERSION);
        // The caller may name the connection of another app, which then sees that this answer is not for its service.
        reply.putBinder(BIND_APPLICATION_SERVER_BINDER, asBinder());
        if (!isManager) {
            reply.putBoolean(BIND_APPLICATION_PERMISSION_GRANTED, Objects.requireNonNull(clientRecord).allowed);
            reply.putBoolean(BIND_APPLICATION_SHOULD_SHOW_REQUEST_PERMISSION_RATIONALE, false);
        } else {
            try {
                Android17Compat.grantRuntimePermission(MANAGER_APPLICATION_ID,
                        WRITE_SECURE_SETTINGS, UserHandleCompat.getUserId(callingUid));
            } catch (Throwable e) {
                LOGGER.w(e, "grant WRITE_SECURE_SETTINGS");
            }
        }
        try {
            application.bindApplication(reply);
        } catch (Throwable e) {
            LOGGER.w(e, "attachApplication");
        }
    }

    @Override
    public void showPermissionConfirmation(int requestCode, @NonNull ClientRecord clientRecord, int callingUid, int callingPid, int userId) {
        // "Block new requests": every request of an app without a grant ends up here. Nothing is stored,
        // so the app can ask again once the setting is off.
        if ((usageOptions & ServerConstants.USAGE_OPTION_BLOCK_REQUESTS) != 0) {
            denyWithoutAsking(requestCode, clientRecord);
            return;
        }

        ApplicationInfo ai = Android17Compat.getApplicationInfo(clientRecord.packageName, 0, userId);
        if (ai == null) {
            return;
        }

        PackageInfo pi = Android17Compat.getPackageInfo(MANAGER_APPLICATION_ID, 0, userId);
        UserInfo userInfo = UserManagerApis.getUserInfo(userId);
        boolean isWorkProfileUser = BuildUtils.atLeast30() ?
                "android.os.usertype.profile.MANAGED".equals(userInfo.userType) :
                (userInfo.flags & UserInfo.FLAG_MANAGED_PROFILE) != 0;
        if (pi == null && !isWorkProfileUser) {
            LOGGER.w("Manager not found in non work profile user %d. Revoke permission", userId);
            denyWithoutAsking(requestCode, clientRecord);
            return;
        }

        Intent intent = new Intent(ServerConstants.REQUEST_PERMISSION_ACTION)
                .setPackage(MANAGER_APPLICATION_ID)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_NEW_DOCUMENT)
                .putExtra("uid", callingUid)
                .putExtra("pid", callingPid)
                .putExtra("requestCode", requestCode)
                .putExtra(ServerConstants.EXTRA_CALL_TOKEN, CALL_TOKEN)
                .putExtra("applicationInfo", ai);
        ActivityManagerApis.startActivityNoThrow(intent, null, isWorkProfileUser ? 0 : userId);
    }

    /** All the user sees of the request is an entry in the log. */
    private void denyWithoutAsking(int requestCode, ClientRecord clientRecord) {
        clientRecord.dispatchRequestPermissionResult(requestCode, false);
        if (blockedRequests.report(clientRecord.uid, SystemClock.elapsedRealtime())) {
            reportToManager(ServerConstants.EXTRA_BLOCKED, clientRecord.packageName);
        }
    }

    @Override
    public void dispatchPermissionConfirmationResult(int requestUid, int requestPid, int requestCode, Bundle data) throws RemoteException {
        if (!isManagerFor(requestUid)) {
            LOGGER.w("dispatchPermissionConfirmationResult called not from the manager package");
            return;
        }

        if (data == null) {
            return;
        }

        // Android may give the UID to another app later.
        if (RemovedApps.isGone(requestUid)) {
            LOGGER.i("dispatchPermissionConfirmationResult: the app of uid %d was removed", requestUid);
            return;
        }

        boolean allowed = data.getBoolean(REQUEST_PERMISSION_REPLY_ALLOWED);
        boolean onetime = data.getBoolean(REQUEST_PERMISSION_REPLY_IS_ONETIME);
        long expiresIn = data.getLong(ServerConstants.REQUEST_PERMISSION_REPLY_EXPIRES_IN_MS);
        // A timed answer is for the whole UID and stays in memory only.
        boolean timed = allowed && onetime && expiresIn > 0;
        // "Allow anyway": adb may not grant the runtime permission here, so the grant lives in the config only.
        boolean configOnly = allowed && !onetime && data.getBoolean(ServerConstants.REQUEST_PERMISSION_REPLY_CONFIG_ONLY);

        LOGGER.i("dispatchPermissionConfirmationResult: uid=%d, pid=%d, requestCode=%d, allowed=%s, onetime=%s",
                requestUid, requestPid, requestCode, Boolean.toString(allowed), Boolean.toString(onetime));

        if (timed) {
            // Before the records are read, so that a client that attaches meanwhile is not missed.
            clientManager.timedGrants.put(requestUid, SystemClock.elapsedRealtime() + expiresIn);
            mainHandler.removeCallbacks(timedGrantsCheck);
            mainHandler.post(timedGrantsCheck);
        }

        if (!onetime && allowed && !configOnly) {
            int userId = UserHandleCompat.getUserId(requestUid);
            List<String> granted = new ArrayList<>();
            try {
                for (String packageName : PackageManagerApis.getPackagesForUidNoThrow(requestUid)) {
                    PackageInfo pi = Android17Compat.getPackageInfo(packageName, PackageManager.GET_PERMISSIONS, userId);
                    if (pi == null || pi.requestedPermissions == null || !ArraysKt.contains(pi.requestedPermissions, PERMISSION)) {
                        continue;
                    }
                    Android17Compat.grantRuntimePermission(packageName, PERMISSION, userId);
                    granted.add(packageName);
                }
            } catch (Throwable tr) {
                // The next start drops a stored grant that has no runtime permission. So nothing is stored
                // and only the requesting process is allowed, as for "Only this time". What was granted
                // in this attempt goes back, so no runtime permission is left without a stored grant.
                LOGGER.w(tr, "can't grant the runtime permission to uid %d, allowing this time only", requestUid);
                onetime = true;
                for (String packageName : granted) {
                    try {
                        Android17Compat.revokeRuntimePermission(packageName, PERMISSION, userId);
                    } catch (Throwable e) {
                        LOGGER.w(e, "can't revoke the partial grant of %s", packageName);
                    }
                }
            }
        }

        List<ClientRecord> records = clientManager.findClients(requestUid);
        List<String> packages = new ArrayList<>();
        if (records.isEmpty()) {
            LOGGER.w("dispatchPermissionConfirmationResult: no client for uid %d was found", requestUid);
            // The client may have exited before the user answered (rish times out after 5 s).
            // Without packages the entry counts as stale and is dropped at the next server start.
            packages.addAll(PackageManagerApis.getPackagesForUidNoThrow(requestUid));
        } else {
            for (ClientRecord record : records) {
                packages.add(record.packageName);
                // A one-time answer is for the requesting process only.
                if (!onetime || timed || record.pid == requestPid) {
                    record.allowed = allowed;
                }
                if (record.pid == requestPid) {
                    record.dispatchRequestPermissionResult(requestCode, allowed);
                }
            }
        }

        if (!onetime) {
            clientManager.timedGrants.remove(requestUid);
            int values = allowed ? ConfigManager.FLAG_ALLOWED : ConfigManager.FLAG_DENIED;
            configManager.update(requestUid, packages, GrantSync.MASK, configOnly ? values | ServerConstants.FLAG_CONFIG_ONLY : values);
            if (!allowed) {
                // Another process of the app may have been allowed "Only this time" before.
                endUse(requestUid);
            }
        }

    }

    /** Ends the timed grants that are over and runs again while there are any. */
    private final Runnable timedGrantsCheck = new Runnable() {

        @Override
        public void run() {
            long now = SystemClock.elapsedRealtime();
            for (int uid : clientManager.timedGrants.due(now)) {
                expireTimedGrant(uid);
            }
            for (int uid : clientManager.timedGrants.dropGone(RemovedApps::isGone)) {
                endUse(uid);
            }
            long delay = clientManager.timedGrants.nextCheckDelay(now);
            if (delay >= 0) {
                mainHandler.postDelayed(this, delay);
            }
        }
    };

    /**
     * Takes the access back once the timed grant of the UID is over. Runs from the timer and before every
     * transaction of the UID, since the timer does not count the time the device sleeps.
     */
    private void expireTimedGrant(int uid) {
        if (!clientManager.timedGrants.expire(uid, SystemClock.elapsedRealtime())) {
            return;
        }
        ShizukuConfig.PackageEntry entry = configManager.find(uid);
        if (entry != null && entry.isAllowed()) {
            return;
        }
        LOGGER.i("the timed grant for uid %d is over", uid);
        // The lock attachApplication holds while it adds a client, so none keeps the grant it just read.
        synchronized (this) {
            for (ClientRecord record : clientManager.findClients(uid)) {
                record.allowed = false;
            }
        }
        int userId = UserHandleCompat.getUserId(uid);
        List<String> packages = PackageManagerApis.getPackagesForUidNoThrow(uid);
        endProcesses(uid, packages, Collections.emptyList());
        for (String packageName : packages) {
            onPermissionRevoked(packageName, userId);
        }
        endUse(uid);
    }

    /**
     * Ends the processes of an app that lost access or a part of it. Every call is checked anyway, but a process can
     * still hold what it got from the system through the server before. Not a force stop: that also takes away the
     * accessibility service, the alarms and the jobs of the app, which have nothing to do with this access.
     *
     * @param revoked the clients of an app whose runtime permission was just revoked, which makes Android end it.
     *                Empty if it was not.
     */
    private static void endProcesses(int uid, Collection<String> packages, List<ClientRecord> revoked) {
        try {
            ProcessShim.killUid(uid, "access through Tsuyu ended");
        } catch (Throwable tr) {
            // Up to the first releases of Android 15 the shell may not do that.
            if (!revoked.isEmpty() && endSoon(revoked)) {
                return;
            }
            LOGGER.w("can't end the processes of uid %d, force stopping it: %s", uid, tr);
            for (String packageName : packages) {
                ActivityManagerApis.forceStopPackageNoThrow(packageName, UserHandleCompat.getUserId(uid));
            }
        }
    }

    /**
     * Ends everything an app without access still runs through the server: its listeners, its user services and
     * the commands it started. Call it once the records and the config say so, else it could start new ones.
     */
    private void endUse(int uid) {
        tsuyuService.events.removeUid(uid);
        // Also covers daemon user services whose app has no attached process.
        getUserServiceManager().removeUserServicesForUid(uid);
        UserServiceProcesses.killClient(uid);
    }

    /** Whether the uid has the runtime permission of this server. An unknown answer counts as no. */
    private static boolean holdsPermission(int uid) {
        try {
            return Android17Compat.checkPermission(PERMISSION, uid) == PackageManager.PERMISSION_GRANTED;
        } catch (RuntimeException e) {
            return false;
        }
    }

    /** Whether the processes of these clients end within two seconds. */
    private static boolean endSoon(List<ClientRecord> records) {
        long end = SystemClock.elapsedRealtime() + 2000;
        while (records.stream().anyMatch(record -> record.client.asBinder().isBinderAlive())) {
            if (SystemClock.elapsedRealtime() > end) {
                return false;
            }
            SystemClock.sleep(20);
        }
        return true;
    }

    @Override
    public int getFlagsForUid(int uid, int mask) {
        if (!isManagerFor(uid)) {
            LOGGER.w("updateFlagsForUid is allowed to be called only from the manager");
            return 0;
        }
        ShizukuConfig.PackageEntry entry = configManager.find(uid);
        int flags = entry == null ? 0 : entry.flags & mask;
        if ((mask & ServerConstants.FLAG_TIMED) != 0) {
            flags |= TimedGrants.flags(clientManager.timedGrants.remaining(uid, SystemClock.elapsedRealtime()));
        }
        return flags;
    }

    @Override
    public void updateFlagsForUid(int uid, int mask, int value) throws RemoteException {
        if (!isManagerFor(uid)) {
            LOGGER.w("updateFlagsForUid is allowed to be called only from the manager");
            return;
        }
        setFlagsForUid(uid, mask, value);
    }

    private void setFlagsForUid(int uid, int mask, int value) throws RemoteException {
        int userId = UserHandleCompat.getUserId(uid);
        // An entry without packages counts as stale and is dropped at the next server start.
        List<String> packages = new ArrayList<>();
        List<ClientRecord> records = clientManager.findClients(uid);
        boolean revoked = false;

        if ((mask & ConfigManager.MASK_PERMISSION) != 0) {
            boolean allowed = (value & ConfigManager.FLAG_ALLOWED) != 0;
            boolean denied = (value & ConfigManager.FLAG_DENIED) != 0;

            // The config-only mark changes with the grant. Such a grant has no runtime permission: adb
            // may neither grant nor revoke it there, and a failing call must not block the change.
            ShizukuConfig.PackageEntry old = configManager.find(uid);
            boolean configOnly = allowed && (value & ServerConstants.FLAG_CONFIG_ONLY) != 0;
            boolean skipRuntime = configOnly || (!allowed && old != null && (old.flags & ServerConstants.FLAG_CONFIG_ONLY) != 0);
            mask |= ServerConstants.FLAG_CONFIG_ONLY;
            if (!configOnly) {
                value &= ~ServerConstants.FLAG_CONFIG_ONLY;
            }

            if (!allowed) {
                clientManager.timedGrants.remove(uid);
            }

            for (ClientRecord record : records) {
                if (!allowed) {
                    record.allowed = false;
                }
            }

            for (String packageName : PackageManagerApis.getPackagesForUidNoThrow(uid)) {
                PackageInfo pi = Android17Compat.getPackageInfo(packageName, PackageManager.GET_PERMISSIONS, userId);
                if (pi == null || pi.requestedPermissions == null || !ArraysKt.contains(pi.requestedPermissions, PERMISSION)) {
                    continue;
                }
                packages.add(packageName);
                if (skipRuntime) {
                    continue;
                }

                int deviceId = 0;//Context.DEVICE_ID_DEFAULT
                if (allowed) {
                    Android17Compat.grantRuntimePermission(packageName, PERMISSION, userId);
                } else {
                    // A failed revoke must not stop the others nor leave the config saying allowed.
                    try {
                        // Without the permission, as with a timed grant, there is nothing to revoke and Android ends nothing.
                        boolean granted = holdsPermission(uid);
                        Android17Compat.revokeRuntimePermission(packageName, PERMISSION, userId);
                        revoked |= granted;
                    } catch (Throwable tr) {
                        LOGGER.w(tr, "can't revoke the runtime permission of %s", packageName);
                    }
                }
            }

            if (allowed) {
                // Only now: where adb may not grant the runtime permission, the grant above threw, and a
                // timed grant must keep its deadline then.
                clientManager.timedGrants.remove(uid);
                for (ClientRecord record : records) {
                    record.allowed = true;
                }
            }
        }

        configManager.update(uid, packages, mask, value);
        if ((mask & ConfigManager.MASK_PERMISSION) != 0 && (value & ConfigManager.FLAG_ALLOWED) != 0) {
            // A process that attached while this ran got the old answer.
            synchronized (this) {
                for (ClientRecord record : clientManager.findClients(uid)) {
                    record.allowed = true;
                }
            }
        }
        if ((mask & ConfigManager.MASK_PERMISSION) != 0 && (value & ConfigManager.FLAG_ALLOWED) == 0) {
            // Last: the access is over, whatever the processes of the app do now. One that attached while this ran
            // may still have got the old answer.
            synchronized (this) {
                for (ClientRecord record : clientManager.findClients(uid)) {
                    record.allowed = false;
                }
            }
            if (!records.isEmpty()) {
                endProcesses(uid, records.stream().map(record -> record.packageName).collect(Collectors.toSet()),
                        revoked ? records : Collections.emptyList());
            }
            for (ClientRecord record : records) {
                onPermissionRevoked(record.packageName, UserHandleCompat.getUserId(record.uid));
            }
            endUse(uid);
        }
    }

    /**
     * Ends the access of an app whose runtime permission the user took away in the settings of Android. That ends the
     * app, so its next process tells, but not what it runs through the server.
     */
    private void checkRuntimePermission(int uid) {
        if (!configManager.isRevokedInAndroid(uid)) {
            return;
        }
        LOGGER.i("the runtime permission of uid %d was taken away in the settings of Android", uid);
        try {
            setFlagsForUid(uid, GrantSync.MASK, 0);
        } catch (RemoteException e) {
            LOGGER.w(e, "setFlagsForUid");
        }
    }

    private void onPermissionRevoked(String packageName, int userId) {
        getUserServiceManager().removeUserServicesForPackage(packageName, userId);
    }

    private ParcelableListSlice<PackageInfo> getApplications(int userId) {
        List<PackageInfo> list = new ArrayList<>();
        List<Integer> users = new ArrayList<>();
        int caller = UserHandleCompat.getUserId(Binder.getCallingUid());
        if (caller != 0) {
            // A manager of another user only sees the apps of that user.
            if (userId == -1 || userId == caller) users.add(caller);
        } else if (userId == -1) {
            users.addAll(UsersCompat.getUserIds());
        } else {
            users.add(userId);
        }

        for (int user : users) {
            for (PackageInfo pi : InstalledPackagesCompat.getInstalledPackagesNoThrow(PackageManager.GET_META_DATA | PackageManager.GET_PERMISSIONS, user)) {
                if (Objects.equals(MANAGER_APPLICATION_ID, pi.packageName)) continue;
                if (pi.applicationInfo == null) continue;

                int uid = pi.applicationInfo.uid;
                int flags = 0;
                ShizukuConfig.PackageEntry entry = configManager.find(uid);
                if (entry != null) {
                    if (entry.packages != null && !entry.packages.contains(pi.packageName))
                        continue;
                    flags = entry.flags & ConfigManager.MASK_PERMISSION;
                }

                if (flags != 0) {
                    list.add(pi);
                } else if (pi.applicationInfo.metaData != null
                        && pi.applicationInfo.metaData.getBoolean("moe.shizuku.client.V3_SUPPORT", false)
                        && pi.requestedPermissions != null
                        && ArraysKt.contains(pi.requestedPermissions, PERMISSION)) {
                    list.add(pi);
                }
            }

        }
        return new ParcelableListSlice<>(list);
    }

    // onCall calls it.
    @SuppressLint("MissingSuperCall")
    @Override
    public boolean onTransact(int code, Parcel data, Parcel reply, int flags) throws RemoteException {
        //LOGGER.d("transact: code=%d, calling uid=%d", code, Binder.getCallingUid());
        int callingUid = Binder.getCallingUid();
        expireTimedGrant(callingUid);
        if (code == ServerConstants.BINDER_TRANSACTION_getApplications) {
            data.enforceInterface(ShizukuApiConstants.BINDER_DESCRIPTOR);
            // The list names apps of every user, which an app without access must not learn.
            enforceManagerPermission("getApplications");
            int userId = data.readInt();
            ParcelableListSlice<PackageInfo> result = getApplications(userId);
            reply.writeNoException();
            result.writeToParcel(reply, android.os.Parcelable.PARCELABLE_WRITE_RETURN_VALUE);
            return true;
        } else if (code == ServerConstants.BINDER_TRANSACTION_setUsageOptions) {
            data.enforceInterface(ShizukuApiConstants.BINDER_DESCRIPTOR);
            enforceManagerPermission("setUsageOptions");
            if (UserHandleCompat.getUserId(callingUid) == 0) {
                usageOptions = data.readInt();
                revokeUnusedDays = data.readInt();
                configManager.setBlockRequests((usageOptions & ServerConstants.USAGE_OPTION_BLOCK_REQUESTS) != 0);
                usageLog.setNamesRecorded((usageOptions & ServerConstants.USAGE_OPTION_ACCESS_LOG) != 0);
                HandlerKt.getWorkerHandler().post(usageIndicatorReset);
                HandlerKt.getWorkerHandler().post(revokeUnusedCheck);
                mainHandler.post(() -> wifiWatch.update(usageOptions));
            }
            reply.writeNoException();
            return true;
        } else if (code == ServerConstants.BINDER_TRANSACTION_getAccessLog) {
            data.enforceInterface(ShizukuApiConstants.BINDER_DESCRIPTOR);
            enforceManagerPermission("getAccessLog");
            int uid = data.readInt();
            enforceManagerFor("getAccessLog", uid);
            List<UsageLog.Access> accesses = usageLog.get(uid);
            reply.writeNoException();
            reply.writeInt(accesses.size());
            for (UsageLog.Access access : accesses) {
                reply.writeString(access.name);
                reply.writeInt(access.count);
                reply.writeLong(access.first);
                reply.writeLong(access.last);
            }
            return true;
        } else if (code == ServerConstants.BINDER_TRANSACTION_clearAccessLog) {
            data.enforceInterface(ShizukuApiConstants.BINDER_DESCRIPTOR);
            enforceManagerPermission("clearAccessLog");
            int uid = data.readInt();
            enforceManagerFor("clearAccessLog", uid);
            usageLog.clear(uid);
            reply.writeNoException();
            return true;
        } else if (code == ServerConstants.BINDER_TRANSACTION_getManagerVersionCode) {
            data.enforceInterface(ShizukuApiConstants.BINDER_DESCRIPTOR);
            enforceManagerPermission("getManagerVersionCode");
            reply.writeNoException();
            reply.writeInt(moe.shizuku.server.BuildConfig.MANAGER_VERSION_CODE);
            return true;
        } else if (code == ServerConstants.BINDER_TRANSACTION_getCallToken) {
            data.enforceInterface(ShizukuApiConstants.BINDER_DESCRIPTOR);
            enforceManagerPermission("getCallToken");
            reply.writeNoException();
            reply.writeLong(CALL_TOKEN);
            return true;
        } else if (code == ServerConstants.BINDER_TRANSACTION_proveServer) {
            data.enforceInterface(ShizukuApiConstants.BINDER_DESCRIPTOR);
            enforceManagerPermission("proveServer");
            IBinder proof = data.readStrongBinder();
            Parcel call = Parcel.obtain();
            try {
                call.writeInterfaceToken(PROOF_DESCRIPTOR);
                proof.transact(code, call, null, 0);
            } finally {
                call.recycle();
            }
            reply.writeNoException();
            return true;
        } else if (code == ServerConstants.BINDER_TRANSACTION_setIdleTimeout) {
            data.enforceInterface(ShizukuApiConstants.BINDER_DESCRIPTOR);
            enforceManagerPermission("setIdleTimeout");
            long timeout = data.readLong();
            if (UserHandleCompat.getUserId(callingUid) == 0) {
                mainHandler.post(() -> setIdleTimeout(timeout));
            }
            return true;
        } else if (code == ServerConstants.BINDER_TRANSACTION_getScopes) {
            data.enforceInterface(ShizukuApiConstants.BINDER_DESCRIPTOR);
            enforceManagerPermission("getScopes");
            int uid = data.readInt();
            enforceManagerFor("getScopes", uid);
            ShizukuConfig.PackageEntry entry = configManager.peek(uid);
            reply.writeNoException();
            reply.writeInt(entry == null || entry.scopes == null ? Scopes.ALL : entry.scopes);
            reply.writeStringList(entry == null || entry.services == null ? new ArrayList<>() : entry.services);
            reply.writeInt(entry == null ? 0 : 1);
            return true;
        } else if (code == ServerConstants.BINDER_TRANSACTION_getLastUses) {
            data.enforceInterface(ShizukuApiConstants.BINDER_DESCRIPTOR);
            enforceManagerPermission("getLastUses");
            int[] uids = data.createIntArray();
            long[] times = new long[uids == null ? 0 : uids.length];
            for (int i = 0; i < times.length; i++) {
                if (!isManagerFor(uids[i])) continue;
                // The stored time lags behind the one in memory, which is lost when the server ends.
                ShizukuConfig.PackageEntry entry = configManager.peek(uids[i]);
                times[i] = Math.max(usageLog.lastUse(uids[i]), entry == null ? 0 : entry.usedAt);
            }
            reply.writeNoException();
            reply.writeLongArray(times);
            return true;
        } else if (code == ServerConstants.BINDER_TRANSACTION_setScopes) {
            data.enforceInterface(ShizukuApiConstants.BINDER_DESCRIPTOR);
            enforceManagerPermission("setScopes");
            int uid = data.readInt();
            enforceManagerFor("setScopes", uid);
            int scopes = data.readInt();
            List<String> services = data.createStringArrayList();
            if (!Scopes.validServices(services)) {
                throw new IllegalArgumentException("Too many system services");
            }
            setScopes(uid, scopes, services);
            reply.writeNoException();
            return true;
        }
        // Only what can last as long as the other side wants. Signing in and short questions must not fail when many apps come at once.
        if (!isApp(callingUid) || Scopes.usedName(code) == null) {
            return onCall(code, data, reply, flags, callingUid);
        }
        CallLimit.CALLS.enter(callingUid);
        try {
            return onCall(code, data, reply, flags, callingUid);
        } finally {
            CallLimit.CALLS.leave(callingUid);
        }
    }

    private boolean onCall(int code, Parcel data, Parcel reply, int flags, int callingUid) throws RemoteException {
        boolean app = isApp(callingUid);
        String used = app ? Scopes.usedName(code) : null;
        IBinder target = null;
        if (used != null) {
            boolean transact = code == ShizukuApiConstants.BINDER_TRANSACTION_transact;
            // Before anything is read from the call: asking a binder of the caller for its descriptor is a
            // call into its process, which only an allowed app may cause.
            enforceCallingPermission(transact ? "transact" : used);
            ShizukuConfig.PackageEntry entry = configManager.peek(callingUid);
            enforceScope(entry, Scopes.ofUse(used), transact ? "transact" : used);
            // The user named the system services the app may call.
            boolean named = transact && entry != null && entry.services != null && !entry.services.isEmpty();
            if (transact && (named || (usageOptions & ServerConstants.USAGE_OPTION_ACCESS_LOG) != 0)) {
                target = peekTarget(data);
            }
            if (named) {
                String descriptor = target == null ? null : target.getInterfaceDescriptor();
                if (!Scopes.allowsService(entry.services, descriptor)) {
                    LOGGER.w("uid %d may not call %s", callingUid, descriptor);
                    throw new SecurityException("The user has not allowed this system service");
                }
            }
        }
        boolean res = super.onTransact(code, data, reply, flags);
        // Reached only if the call was allowed: a denied one throws.
        if (used != null) {
            if (target != null) {
                // transactRemote has asked the binder, which comes from the app, for its descriptor. As
                // long as the binder is held the answer is cached, so the app is not asked a second time.
                try {
                    String descriptor = target.getInterfaceDescriptor();
                    if (descriptor != null) {
                        used = descriptor;
                    }
                } catch (Throwable ignored) {
                }
            }
            recordUse(callingUid, used);
        } else if (app && (code == ServerConstants.TRANSACTION_attachApplication
                || code == ServerConstants.TRANSACTION_attachApplicationLegacy)) {
            long now = System.currentTimeMillis();
            // An app that only talks to its user service or remote process never comes by here again.
            // Its processes still attach, which keeps its grant from looking unused.
            if (usageLog.storeDue(callingUid, now)) {
                configManager.markUsed(callingUid, now);
            }
        }
        return res;
    }

    @Override
    protected boolean limitsCalls(int uid) {
        return isApp(uid);
    }

    /** Neither the manager nor the server itself. */
    boolean isApp(int uid) {
        return uid != OsUtils.getUid() && UserHandleCompat.getAppId(uid) != managerAppId;
    }

    /** Notes in the usage log that an app used its access. */
    private void recordUse(int uid, String used) {
        long now = System.currentTimeMillis();
        int recorded = usageLog.record(uid, used, now);
        usageLog.used(SystemClock.elapsedRealtime());
        if ((recorded & UsageLog.STORE_DUE) != 0) {
            configManager.markUse(uid, now);
        }
        if ((recorded & UsageLog.BECAME_ACTIVE) != 0 && (usageOptions & ServerConstants.USAGE_OPTION_INDICATOR) != 0) {
            HandlerKt.getWorkerHandler().post(usageIndicatorCheck);
        }
    }

    private final TsuyuService tsuyuService = new TsuyuService(this);

    @Override
    public IBinder getTsuyuService() {
        enforceCallingPermission("getTsuyuService");
        return tsuyuService;
    }

    /**
     * The check of every call of the Tsuyu service: the caller must be allowed right now. What it used goes
     * to the usage log.
     */
    void enforceTsuyu(String name, int scope) {
        int callingUid = Binder.getCallingUid();
        expireTimedGrant(callingUid);
        enforceCallingPermission(name);
        if (isApp(callingUid)) {
            enforceScope(configManager.peek(callingUid), scope, name);
            recordUse(callingUid, ServerConstants.ACCESS_TSUYU + name);
        }
    }

    /** For an operation on a user: an app reaches only its own, so that profiles stay apart. */
    void enforceTsuyu(String name, int scope, int userId) {
        enforceTsuyu(name, scope);
        int callingUid = Binder.getCallingUid();
        if (isApp(callingUid) && !Scopes.ownUser(callingUid, userId)) {
            LOGGER.w("uid %d may not use %s for user %d", callingUid, name, userId);
            throw new SecurityException("An app can only act on its own user");
        }
    }

    /**
     * Whether the app of the UID may get the events of the stream right now, by what the server holds: its
     * scopes, its grant and a timed grant that may be over without the server having taken it back yet.
     */
    boolean mayListen(int uid, int stream) {
        if (!isApp(uid)) {
            return true;
        }
        ShizukuConfig.PackageEntry entry = configManager.peek(uid);
        int scope = stream == TsuyuConstants.EVENT_PACKAGES ? TsuyuConstants.SCOPE_EVENT_PACKAGES : TsuyuConstants.SCOPE_EVENT_APP_OPS;
        boolean kept = entry != null && entry.isAllowed();
        if ((entry != null && !Scopes.allows(entry.scopes, scope))
                || (!kept && clientManager.timedGrants.isOver(uid, SystemClock.elapsedRealtime()))) {
            return false;
        }
        List<ClientRecord> records = clientManager.findClients(uid);
        for (ClientRecord record : records) {
            if (record.allowed) {
                return true;
            }
        }
        // A legacy client has no record.
        return kept && records.isEmpty();
    }

    /** For getStartInfo of the Tsuyu service. */
    Bundle startInfo() {
        Bundle res = new Bundle();
        res.putInt(TsuyuConstants.START_MODE, OsUtils.getUid() == 0 ? TsuyuConstants.START_MODE_ROOT : TsuyuConstants.START_MODE_ADB);
        res.putLong(TsuyuConstants.START_UPTIME, SystemClock.elapsedRealtime() - startTime);
        res.putLong(TsuyuConstants.START_IDLE_TIMEOUT, idleTimeout);
        return res;
    }

    /** The SCOPE values the user left to the app that is calling. */
    int callingScopes() {
        ShizukuConfig.PackageEntry entry = configManager.peek(Binder.getCallingUid());
        return entry == null || entry.scopes == null ? Scopes.ALL : entry.scopes;
    }

    private static void enforceScope(@Nullable ShizukuConfig.PackageEntry entry, int scope, String what) {
        if (entry != null && !Scopes.allows(entry.scopes, scope)) {
            LOGGER.w("uid %d may not use %s", entry.uid, what);
            throw new SecurityException("The user has not allowed this part of the access");
        }
    }

    /** What the manager sends for an app. All scopes and no named service mean that the app is not limited. */
    private void setScopes(int uid, int scopes, List<String> services) {
        if (!isApp(uid)) {
            return;
        }
        ShizukuConfig.PackageEntry entry = configManager.peek(uid);
        boolean reduces = Scopes.reduces(entry == null ? null : entry.scopes, scopes)
                || Scopes.reducesServices(entry == null ? null : entry.services, services);
        List<String> packages = PackageManagerApis.getPackagesForUidNoThrow(uid);
        boolean stored = configManager.setScopes(uid, packages, (scopes & Scopes.ALL) == Scopes.ALL ? null : scopes,
                services == null || services.isEmpty() ? null : services);
        boolean clientAllowed = false;
        for (ClientRecord record : clientManager.findClients(uid)) {
            clientAllowed |= record.allowed;
        }
        if (Scopes.endsUse(reduces, entry != null && entry.isAllowed(),
                clientManager.timedGrants.isActive(uid, SystemClock.elapsedRealtime()), clientAllowed)) {
            // What the app started with the scopes it had ends, as with a revoke.
            endProcesses(uid, packages, Collections.emptyList());
            endUse(uid);
        }
        if (!stored) {
            // The manager must not show as saved what the next start of the server forgets.
            throw new IllegalStateException("The limit could not be stored and lasts only until the server stops");
        }
    }

    /** The grants that were revoked as unused and are not in the log of the manager yet. Worker thread only. */
    private final ArrayList<String> revokedToReport = new ArrayList<>();

    /**
     * Drops what is left of apps that are gone, ends the grants that were taken away in the settings of Android, then
     * revokes those that were not used for the time chosen in the manager. Runs whenever the manager sends its
     * settings, which it does at every server start, and once a day. No grant counts as unused in the first minutes the
     * server runs, and an app with a live process, user service or remote process (which ends with its process)
     * counts as using its grant.
     */
    private final Runnable revokeUnusedCheck = new Runnable() {

        @Override
        public void run() {
            Handler handler = HandlerKt.getWorkerHandler();
            handler.removeCallbacks(this);
            getUserServiceManager().removeUserServicesOfRemovedApps();
            for (int uid : configManager.uids()) {
                checkApp(uid);
            }
            long uptime = SystemClock.elapsedRealtime() - startTime;
            int days = uptime < UnusedGrants.GRACE ? 0 : revokeUnusedDays;
            long now = System.currentTimeMillis();
            for (int uid : configManager.unusedGrants(now, days)) {
                List<String> names = PackageManagerApis.getPackagesForUidNoThrow(uid);
                if (names.isEmpty()) {
                    // No answer: an app that is gone has no entry anymore.
                    continue;
                }
                if (!clientManager.findClients(uid).isEmpty() || getUserServiceManager().hasUserServices(uid)) {
                    configManager.markUsed(uid, now);
                    continue;
                }
                LOGGER.i("revoke the grant of uid %d: not used for %d days", uid, days);
                try {
                    setFlagsForUid(uid, ConfigManager.MASK_PERMISSION, 0);
                    revokedToReport.add(names.get(0));
                } catch (Throwable tr) {
                    LOGGER.w(tr, "revoke the unused grant of uid %d", uid);
                }
            }
            // What the manager does not get is sent again with the next run.
            if (!revokedToReport.isEmpty()) {
                ArrayList<String> revoked = new ArrayList<>(revokedToReport);
                revokedToReport.clear();
                Bundle extras = new Bundle();
                extras.putStringArrayList(ServerConstants.EXTRA_REVOKED, revoked);
                sendUsageToManager(extras, () -> revokedToReport.addAll(revoked));
            }
            if (configManager.isGrantsLost() && !reportingGrantsLost) {
                reportingGrantsLost = true;
                Bundle extras = new Bundle();
                extras.putBoolean(ServerConstants.EXTRA_GRANTS_LOST, true);
                // Stored as told only once it is: this server may end before.
                sendUsageToManager(extras, () -> {
                    reportingGrantsLost = false;
                    configManager.setGrantsLost(false);
                }, () -> reportingGrantsLost = false);
            }
            handler.postDelayed(this, UnusedGrants.nextCheck(uptime));
        }
    };

    /** Whether the message about lost access is on its way. Worker thread only. */
    private boolean reportingGrantsLost;

    /** The UIDs the manager shows as using the server. Null to send them in any case. Worker thread only. */
    private List<Integer> shownUids = new ArrayList<>();

    /**
     * Tells the manager which apps are using the server whenever that changes. Started by the first use
     * of an app and scheduled again only while an app is active.
     */
    private final Runnable usageIndicatorCheck = new Runnable() {

        @Override
        public void run() {
            Handler handler = HandlerKt.getWorkerHandler();
            handler.removeCallbacks(this);
            long now = System.currentTimeMillis();
            List<Integer> active = (usageOptions & ServerConstants.USAGE_OPTION_INDICATOR) != 0
                    ? usageLog.active(now) : new ArrayList<>();
            if (!active.equals(shownUids)) {
                ArrayList<String> packages = new ArrayList<>();
                for (int uid : active) {
                    List<String> names = PackageManagerApis.getPackagesForUidNoThrow(uid);
                    packages.add(names.isEmpty() ? String.valueOf(uid) : names.get(0));
                }
                Bundle extras = new Bundle();
                extras.putStringArrayList(ServerConstants.EXTRA_ACTIVE, packages);
                shownUids = active;
                // What the manager did not get, while it is updated for example, is sent again.
                sendUsageToManager(extras, () -> {
                    shownUids = null;
                    handler.removeCallbacks(this);
                    handler.postDelayed(this, UsageLog.ACTIVE_WINDOW);
                });
            }
            long delay = active.isEmpty() ? -1 : usageLog.nextCheckDelay(now);
            if (delay >= 0) {
                handler.postDelayed(this, delay);
            }
        }
    };

    /** The manager sent its settings, so it may have started anew and lost what it showed. */
    private final Runnable usageIndicatorReset = () -> {
        shownUids = null;
        usageIndicatorCheck.run();
    };

    private final WifiWatch wifiWatch = new WifiWatch(() -> {
        Bundle extras = new Bundle();
        extras.putBoolean(ServerConstants.EXTRA_WIFI, true);
        sendUsageToManager(extras, null);
    });

    static void reportToManager(String extra, String packageName) {
        Bundle extras = new Bundle();
        extras.putStringArrayList(extra, new ArrayList<>(Collections.singletonList(packageName)));
        sendUsageToManager(extras, null);
    }

    /**
     * The reports run one after another in a line of their own: a manager that hangs must hold up neither the worker
     * thread, which also stores the grants, nor the binder on its way to the manager.
     */
    private static final int REPORTS = -1;

    /** @param failed runs on the worker thread if the manager did not get it */
    private static void sendUsageToManager(Bundle extras, @Nullable Runnable failed) {
        sendUsageToManager(extras, null, failed);
    }

    /** Both callbacks run on the worker thread. */
    private static void sendUsageToManager(Bundle extras, @Nullable Runnable sent, @Nullable Runnable failed) {
        AppCalls.run(REPORTS, () -> {
            Runnable then = sendUsageToManager(extras) ? sent : failed;
            if (then != null) HandlerKt.getWorkerHandler().post(then);
        });
    }

    /**
     * Calls the provider of the manager in the main user, which also starts the app if it does not run.
     *
     * @return whether the manager got it
     */
    private static boolean sendUsageToManager(Bundle extras) {
        String name = MANAGER_APPLICATION_ID + ".shizuku";
        extras.putLong(ServerConstants.EXTRA_CALL_TOKEN, CALL_TOKEN);
        IContentProvider provider = null;
        try {
            provider = ActivityManagerApis.getContentProviderExternal(name, 0, null, name);
            return provider != null
                    && IContentProviderUtils.callCompat(provider, null, name, ServerConstants.PROVIDER_METHOD_USAGE, null, extras) != null;
        } catch (Throwable tr) {
            LOGGER.w(tr, "sendUsageToManager");
            return false;
        } finally {
            if (provider != null) {
                try {
                    ActivityManagerApis.removeContentProviderExternal(name, null);
                } catch (Throwable tr) {
                    LOGGER.w(tr, "removeContentProviderExternal");
                }
            }
        }
    }

    /** The binder a transactRemote call is for. Reads nothing else and leaves the parcel as it was. */
    @Nullable
    private static IBinder peekTarget(Parcel data) {
        int position = data.dataPosition();
        try {
            data.enforceInterface(ShizukuApiConstants.BINDER_DESCRIPTOR);
            return data.readStrongBinder();
        } catch (Throwable tr) {
            return null;
        } finally {
            data.setDataPosition(position);
        }
    }

    private volatile long idleTimeout;
    /** When a user service or a remote process was last seen. */
    private long lastBusy;

    private long idleDelay() {
        long now = SystemClock.elapsedRealtime();
        boolean busy = getUserServiceManager().hasUserServices() || IdleStop.hasLiveChildren();
        if (busy) {
            lastBusy = now;
        }
        return IdleStop.delay(idleTimeout, busy, Math.max(usageLog.lastUse(), lastBusy), now);
    }

    /** Stops the server once it was idle for the timeout the manager sent. Not scheduled while that is 0. */
    private final Runnable idleCheck = new Runnable() {

        @Override
        public void run() {
            long delay = idleDelay();
            if (delay == 0) {
                LOGGER.i("idle for %d ms, exiting", idleTimeout);
                IdleStop.stopping = true;
                // Told first, so that the manager does not take the death for a crash.
                tellManagersIdleStop(false);
                // That took a while, and an app may have called meanwhile.
                delay = idleDelay();
                if (delay == 0) {
                    configManager.flush();
                    System.exit(0);
                }
                LOGGER.i("in use again, not exiting");
                IdleStop.stopping = false;
                tellManagersIdleStop(true);
                // A manager that was started by the first call has no binder yet.
                sendBinderToManager();
            }
            mainHandler.postDelayed(this, delay);
        }
    };

    /** Calls the provider of the manager in every user, the main user last: its manager is the one that restarts the server. */
    private void tellManagersIdleStop(boolean canceled) {
        String name = MANAGER_APPLICATION_ID + ".shizuku";
        Bundle extras = new Bundle();
        extras.putBoolean(ServerConstants.EXTRA_CANCELED, canceled);
        extras.putLong(ServerConstants.EXTRA_CALL_TOKEN, CALL_TOKEN);
        List<Integer> userIds = new ArrayList<>(UsersCompat.getUserIds());
        userIds.remove((Integer) 0);
        userIds.add(0);
        for (int userId : userIds) {
            // A manager that hangs must not keep the server from its end.
            AppCalls.runAndWait(userId * UserHandleCompat.PER_USER_RANGE + managerAppId, IdleStop.TELL_TIMEOUT_MS,
                    () -> tellManagerIdleStop(name, userId, extras));
        }
    }

    private static void tellManagerIdleStop(String name, int userId, Bundle extras) {
        IContentProvider provider = null;
        try {
            provider = ActivityManagerApis.getContentProviderExternal(name, userId, null, name);
            if (provider != null) {
                IContentProviderUtils.callCompat(provider, null, name, ServerConstants.PROVIDER_METHOD_IDLE_STOP, null, extras);
            }
        } catch (Throwable tr) {
            LOGGER.w(tr, "failed to tell the manager in user %d about the idle stop", userId);
        } finally {
            // Also after a failed call, or the reference stays for as long as the server runs.
            if (provider != null) {
                try {
                    ProviderShim.remove(name, null, userId);
                } catch (Throwable tr) {
                    LOGGER.w(tr, "removeContentProviderExternal");
                }
            }
        }
    }

    private void setIdleTimeout(long timeout) {
        if (timeout == idleTimeout) {
            return;
        }
        idleTimeout = timeout;
        mainHandler.removeCallbacks(idleCheck);
        if (timeout > 0) {
            mainHandler.postDelayed(idleCheck, timeout);
        }
    }

    void sendBinderToClient() {
        Map<Integer, Set<String>> running = RunningPackages.get();
        for (int userId : UsersCompat.getUserIds()) {
            sendBinderToClient(this, userId, running);
        }
    }

    /** Only to the apps that run: the call would start the others. They get the binder from BinderSender when they start. */
    private static void sendBinderToClient(Binder binder, int userId, Map<Integer, Set<String>> running) {
        try {
            Stream<PackageInfo> packages =
                InstalledPackagesCompat.getInstalledPackagesNoThrow(
                    PackageManager.GET_PERMISSIONS, userId
                )
                .stream()
                .filter(pi -> pi != null && pi.applicationInfo != null && pi.requestedPermissions != null)
                .filter(pi -> ArraysKt.contains(pi.requestedPermissions, PERMISSION))
                .filter(pi -> RunningPackages.contains(running, pi.packageName, userId));

            LOGGER.i("sending binders");
            packages.forEach(pi -> {
                BinderSender.runsAlready(pi.applicationInfo.uid);
                AppCalls.run(pi.applicationInfo.uid, () -> sendBinderToUserApp(binder, pi.packageName, userId));
            });
        } catch (Throwable tr) {
            LOGGER.e("exception when call getInstalledPackages", tr);
        }
    }

    void sendBinderToManager() {
        for (int userId : UsersCompat.getUserIds()) {
            sendBinderToManager(userId, 1);
        }
    }

    /** @param attempt 1 for the first */
    void sendBinderToManager(int userId, int attempt) {
        // The manager can hang like any other app.
        AppCalls.run(userId * UserHandleCompat.PER_USER_RANGE + managerAppId, () -> sendBinderToManagerNow(userId, attempt));
    }

    private void sendBinderToManagerNow(int userId, int attempt) {
        boolean success = sendBinderToUserApp(this, MANAGER_APPLICATION_ID, userId);
        if (BinderSendRetry.shouldRetry(attempt, success)) {
            // The provider is not ready while the app is being updated. Never force-stop the app
            // here: that would also kill its receiver that restarts the server after an update.
            HandlerUtil.getMainHandler().postDelayed(
                    () -> sendBinderToManager(userId, attempt + 1), BinderSendRetry.DELAY_MS);
        } else if (!success) {
            LOGGER.e("failed to send binder to %s in user %d after %d attempts", MANAGER_APPLICATION_ID, userId, attempt);
        } else if (attempt > 1) {
            LOGGER.i("retry succeeded");
        }
    }

    static boolean sendBinderToUserApp(Binder binder, String packageName, int userId) {
        if (IdleStop.stopping) {
            return false;
        }
        try {
            DeviceIdleControllerApis.addPowerSaveTempWhitelistApp(packageName, 30 * 1000, userId,
                    316/* PowerExemptionManager#REASON_SHELL */, "shell");
        } catch (Throwable tr) {
            LOGGER.e(tr, "Failed to add %d:%s to power save temp whitelist", userId, packageName);
        }

        String name = packageName + ".shizuku";
        IContentProvider provider = null;

        /*
         When we pass IBinder through binder (and really crossed process), the receive side (here is system_server process)
         will always get a new instance of android.os.BinderProxy.

         In the implementation of getContentProviderExternal and removeContentProviderExternal, received
         IBinder is used as the key of a HashMap. But hashCode() is not implemented by BinderProxy, so
         removeContentProviderExternal will never work.

         Luckily, we can pass null. When token is token, count will be used.
         */
        IBinder token = null;

        try {
            provider = ActivityManagerApis.getContentProviderExternal(name, userId, token, name);
            if (provider == null) {
                LOGGER.e("provider is null %s %d", name, userId);
                return false;
            }
            if (!provider.asBinder().pingBinder()) {
                LOGGER.e("provider is dead %s %d", name, userId);
                return false;
            }

            Bundle extra = new Bundle();
            extra.putParcelable("moe.shizuku.privileged.api.intent.extra.BINDER", new BinderContainer(binder));

            Bundle reply = IContentProviderUtils.callCompat(provider, null, name, "sendBinder", null, extra);
            if (reply != null) {
                LOGGER.i("send binder to user app %s in user %d", packageName, userId);
                return true;
            } else {
                LOGGER.w("failed to send binder to user app %s in user %d", packageName, userId);
                return false;
            }
        } catch (Throwable tr) {
            LOGGER.e(tr, "failed to send binder to user app %s in user %d", packageName, userId);
            return false;
        } finally {
            if (provider != null) {
                try {
                    ProviderShim.remove(name, token, userId);
                } catch (Throwable tr) {
                    LOGGER.w(tr, "removeContentProviderExternal");
                }
            }
        }
    }

    // ------ Sui only ------

    @Override
    public void dispatchPackageChanged(Intent intent) throws RemoteException {

    }

    @Override
    public boolean isHidden(int uid) throws RemoteException {
        return false;
    }
}
