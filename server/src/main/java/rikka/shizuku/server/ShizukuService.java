package rikka.shizuku.server;

import static android.Manifest.permission.WRITE_SECURE_SETTINGS;
import static rikka.shizuku.ShizukuApiConstants.ATTACH_APPLICATION_API_VERSION;
import static rikka.shizuku.ShizukuApiConstants.ATTACH_APPLICATION_PACKAGE_NAME;
import static rikka.shizuku.ShizukuApiConstants.BIND_APPLICATION_PERMISSION_GRANTED;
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
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.io.File;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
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
import rikka.shizuku.server.api.IContentProviderUtils;
import rikka.shizuku.server.ktx.HandlerKt;
import rikka.shizuku.server.util.HandlerUtil;
import rikka.shizuku.server.util.InstalledPackagesCompat;
import rikka.shizuku.server.util.UserHandleCompat;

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

        Looper.prepareMainLooper();
        new ShizukuService();
        Looper.loop();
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
    private volatile int usageOptions;
    private volatile int revokeUnusedDays;

    // The codes of IShizukuService.aidl and of rish (its first code, see Service). The generated
    // constants are not visible here.
    private static final int TRANSACTION_newProcess = 7;
    private static final int TRANSACTION_addUserService = 11;
    private static final int TRANSACTION_rishCreateHost = 30000;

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

        ApkChangedObservers.start(ai.sourceDir, () -> {
            if (getManagerApplicationInfo() == null) {
                LOGGER.w("manager app is uninstalled in user 0, exiting...");
                System.exit(ServerConstants.MANAGER_APP_NOT_FOUND);
            }
        });

        BinderSender.register(this);

        mainHandler.post(() -> {
            sendBinderToClient();
            sendBinderToManager();
        });
    }

    @Override
    public ShizukuUserServiceManager onCreateUserServiceManager() {
        return new ShizukuUserServiceManager();
    }

    @Override
    public ShizukuClientManager onCreateClientManager() {
        return new ShizukuClientManager(getConfigManager());
    }

    @Override
    public ShizukuConfigManager onCreateConfigManager() {
        return new ShizukuConfigManager();
    }

    @Override
    public boolean checkCallerManagerPermission(String func, int callingUid, int callingPid) {
        return UserHandleCompat.getAppId(callingUid) == managerAppId;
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

        clientRecord = clientManager.findClient(callingUid, callingPid);
        if (clientRecord == null) {
            synchronized (this) {
                clientRecord = clientManager.addClient(callingUid, callingPid, application, requestPackageName, apiVersion);
            }
            if (clientRecord == null) {
                LOGGER.w("Add client failed");
                return;
            }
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
        if (!isManager) {
            reply.putBoolean(BIND_APPLICATION_PERMISSION_GRANTED, Objects.requireNonNull(clientRecord).allowed);
            reply.putBoolean(BIND_APPLICATION_SHOULD_SHOW_REQUEST_PERMISSION_RATIONALE, false);
        } else {
            try {
                Android17Compat.grantRuntimePermission(MANAGER_APPLICATION_ID,
                        WRITE_SECURE_SETTINGS, UserHandleCompat.getUserId(callingUid));
            } catch (RemoteException e) {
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
            clientRecord.dispatchRequestPermissionResult(requestCode, false);
            return;
        }

        Intent intent = new Intent(ServerConstants.REQUEST_PERMISSION_ACTION)
                .setPackage(MANAGER_APPLICATION_ID)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_NEW_DOCUMENT)
                .putExtra("uid", callingUid)
                .putExtra("pid", callingPid)
                .putExtra("requestCode", requestCode)
                .putExtra("applicationInfo", ai);
        ActivityManagerApis.startActivityNoThrow(intent, null, isWorkProfileUser ? 0 : userId);
    }

    @Override
    public void dispatchPermissionConfirmationResult(int requestUid, int requestPid, int requestCode, Bundle data) throws RemoteException {
        if (UserHandleCompat.getAppId(Binder.getCallingUid()) != managerAppId) {
            LOGGER.w("dispatchPermissionConfirmationResult called not from the manager package");
            return;
        }

        if (data == null) {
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
        }

        if (!onetime && allowed && !configOnly) {
            int userId = UserHandleCompat.getUserId(requestUid);

            for (String packageName : PackageManagerApis.getPackagesForUidNoThrow(requestUid)) {
                PackageInfo pi = Android17Compat.getPackageInfo(packageName, PackageManager.GET_PERMISSIONS, userId);
                if (pi == null || pi.requestedPermissions == null || !ArraysKt.contains(pi.requestedPermissions, PERMISSION)) {
                    continue;
                }

                int deviceId = 0;//Context.DEVICE_ID_DEFAULT
                if (allowed) {
                    Android17Compat.grantRuntimePermission(packageName, PERMISSION, userId);
                } else {
                    Android17Compat.revokeRuntimePermission(packageName, PERMISSION, userId);
                }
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
        // Also ends the remote processes and user services the app started, as a revoke does.
        int userId = UserHandleCompat.getUserId(uid);
        for (String packageName : PackageManagerApis.getPackagesForUidNoThrow(uid)) {
            ActivityManagerApis.forceStopPackageNoThrow(packageName, userId);
            onPermissionRevoked(packageName);
        }
    }

    @Override
    public int getFlagsForUid(int uid, int mask) {
        if (UserHandleCompat.getAppId(Binder.getCallingUid()) != managerAppId) {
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
        if (UserHandleCompat.getAppId(Binder.getCallingUid()) != managerAppId) {
            LOGGER.w("updateFlagsForUid is allowed to be called only from the manager");
            return;
        }
        setFlagsForUid(uid, mask, value);
    }

    private void setFlagsForUid(int uid, int mask, int value) throws RemoteException {
        int userId = UserHandleCompat.getUserId(uid);
        // An entry without packages counts as stale and is dropped at the next server start.
        List<String> packages = new ArrayList<>();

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

            clientManager.timedGrants.remove(uid);

            List<ClientRecord> records = clientManager.findClients(uid);
            for (ClientRecord record : records) {
                if (!allowed) {
                    record.allowed = false;
                    ActivityManagerApis.forceStopPackageNoThrow(record.packageName, UserHandleCompat.getUserId(record.uid));
                    onPermissionRevoked(record.packageName);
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
                    Android17Compat.revokeRuntimePermission(packageName, PERMISSION, userId);
                }
            }

            if (allowed) {
                // Only now: where adb may not grant the runtime permission, the grant above threw.
                for (ClientRecord record : records) {
                    record.allowed = true;
                }
            } else {
                // Also covers daemon user services whose app has no attached process
                getUserServiceManager().removeUserServicesForUid(uid);
            }
        }

        configManager.update(uid, packages, mask, value);
    }

    private void onPermissionRevoked(String packageName) {
        // TODO add runtime permission listener
        getUserServiceManager().removeUserServicesForPackage(packageName);
    }

    private ParcelableListSlice<PackageInfo> getApplications(int userId) {
        List<PackageInfo> list = new ArrayList<>();
        List<Integer> users = new ArrayList<>();
        if (userId == -1) {
            users.addAll(UserManagerApis.getUserIdsNoThrow());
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

    @Override
    public boolean onTransact(int code, Parcel data, Parcel reply, int flags) throws RemoteException {
        //LOGGER.d("transact: code=%d, calling uid=%d", code, Binder.getCallingUid());
        int callingUid = Binder.getCallingUid();
        expireTimedGrant(callingUid);
        if (code == ServerConstants.BINDER_TRANSACTION_getApplications) {
            data.enforceInterface(ShizukuApiConstants.BINDER_DESCRIPTOR);
            int userId = data.readInt();
            ParcelableListSlice<PackageInfo> result = getApplications(userId);
            reply.writeNoException();
            result.writeToParcel(reply, android.os.Parcelable.PARCELABLE_WRITE_RETURN_VALUE);
            return true;
        } else if (code == ServerConstants.BINDER_TRANSACTION_setUsageOptions) {
            data.enforceInterface(ShizukuApiConstants.BINDER_DESCRIPTOR);
            enforceManagerPermission("setUsageOptions");
            usageOptions = data.readInt();
            revokeUnusedDays = data.readInt();
            usageLog.setNamesRecorded((usageOptions & ServerConstants.USAGE_OPTION_ACCESS_LOG) != 0);
            HandlerKt.getWorkerHandler().post(usageIndicatorReset);
            HandlerKt.getWorkerHandler().post(revokeUnusedCheck);
            reply.writeNoException();
            return true;
        } else if (code == ServerConstants.BINDER_TRANSACTION_getAccessLog) {
            data.enforceInterface(ShizukuApiConstants.BINDER_DESCRIPTOR);
            enforceManagerPermission("getAccessLog");
            List<UsageLog.Access> accesses = usageLog.get(data.readInt());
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
            usageLog.clear(data.readInt());
            reply.writeNoException();
            return true;
        }
        String used = usedName(code, data, callingUid);
        boolean res = super.onTransact(code, data, reply, flags);
        // Reached only if the call was allowed: a denied one throws.
        if (used != null) {
            long now = System.currentTimeMillis();
            int recorded = usageLog.record(callingUid, used, now);
            if ((recorded & UsageLog.STORE_DUE) != 0) {
                configManager.markUsed(callingUid, now);
            }
            if ((recorded & UsageLog.BECAME_ACTIVE) != 0 && (usageOptions & ServerConstants.USAGE_OPTION_INDICATOR) != 0) {
                HandlerKt.getWorkerHandler().post(usageIndicatorCheck);
            }
        }
        return res;
    }

    /**
     * Revokes the grants that were not used for the time chosen in the manager. Runs whenever the manager
     * sends its settings, which it does at every server start, and once a day while turned on.
     */
    private final Runnable revokeUnusedCheck = new Runnable() {

        @Override
        public void run() {
            Handler handler = HandlerKt.getWorkerHandler();
            handler.removeCallbacks(this);
            int days = revokeUnusedDays;
            ArrayList<String> revoked = new ArrayList<>();
            for (int uid : configManager.unusedGrants(System.currentTimeMillis(), days)) {
                LOGGER.i("revoke the grant of uid %d: not used for %d days", uid, days);
                List<String> names = PackageManagerApis.getPackagesForUidNoThrow(uid);
                try {
                    setFlagsForUid(uid, ConfigManager.MASK_PERMISSION, 0);
                    revoked.add(names.isEmpty() ? String.valueOf(uid) : names.get(0));
                } catch (Throwable tr) {
                    LOGGER.w(tr, "revoke the unused grant of uid %d", uid);
                }
            }
            if (!revoked.isEmpty()) {
                Bundle extras = new Bundle();
                extras.putStringArrayList(ServerConstants.EXTRA_REVOKED, revoked);
                sendUsageToManager(extras);
            }
            if (days > 0) {
                handler.postDelayed(this, UnusedGrants.DAY);
            }
        }
    };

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
                shownUids = active;
                ArrayList<String> packages = new ArrayList<>();
                for (int uid : active) {
                    List<String> names = PackageManagerApis.getPackagesForUidNoThrow(uid);
                    packages.add(names.isEmpty() ? String.valueOf(uid) : names.get(0));
                }
                Bundle extras = new Bundle();
                extras.putStringArrayList(ServerConstants.EXTRA_ACTIVE, packages);
                sendUsageToManager(extras);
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

    /** Calls the provider of the manager in every user, which also starts the app if it does not run. */
    private static void sendUsageToManager(Bundle extras) {
        String name = MANAGER_APPLICATION_ID + ".shizuku";
        for (int userId : UserManagerApis.getUserIdsNoThrow()) {
            IContentProvider provider = null;
            try {
                provider = ActivityManagerApis.getContentProviderExternal(name, userId, null, name);
                if (provider != null) {
                    IContentProviderUtils.callCompat(provider, null, name, ServerConstants.PROVIDER_METHOD_USAGE, null, extras);
                }
            } catch (Throwable tr) {
                LOGGER.w(tr, "sendUsageToManager: user %d", userId);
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
    }

    /**
     * What a transaction of an app uses: the interface of the system service it calls, the shell or a user
     * service; empty if the name is not known or not needed. Null if it uses nothing. Only the target of
     * a call is read, never its arguments.
     */
    @Nullable
    private String usedName(int code, Parcel data, int callingUid) {
        if (callingUid == OsUtils.getUid() || UserHandleCompat.getAppId(callingUid) == managerAppId) {
            return null;
        }
        switch (code) {
            case ShizukuApiConstants.BINDER_TRANSACTION_transact:
                if ((usageOptions & ServerConstants.USAGE_OPTION_ACCESS_LOG) == 0) {
                    return "";
                }
                int position = data.dataPosition();
                try {
                    data.enforceInterface(ShizukuApiConstants.BINDER_DESCRIPTOR);
                    String descriptor = data.readStrongBinder().getInterfaceDescriptor();
                    return descriptor == null ? "" : descriptor;
                } catch (Throwable tr) {
                    return "";
                } finally {
                    data.setDataPosition(position);
                }
            case TRANSACTION_newProcess:
            case TRANSACTION_rishCreateHost:
                return ServerConstants.ACCESS_SHELL;
            case TRANSACTION_addUserService:
                return ServerConstants.ACCESS_USER_SERVICE;
            default:
                return null;
        }
    }

    void sendBinderToClient() {
        for (int userId : UserManagerApis.getUserIdsNoThrow()) {
            sendBinderToClient(this, userId);
        }
    }

    private static void sendBinderToClient(Binder binder, int userId) {
        try {
            Stream<PackageInfo> packages =
                InstalledPackagesCompat.getInstalledPackagesNoThrow(
                    PackageManager.GET_PERMISSIONS, userId
                )
                .stream()
                .filter(pi -> pi != null && pi.requestedPermissions != null)
                .filter(pi -> ArraysKt.contains(pi.requestedPermissions, PERMISSION));

            LOGGER.i("sending binders");
            packages
                .parallel()
                .forEach(pi -> {
                    sendBinderToUserApp(binder, pi.packageName, userId);
                });
            LOGGER.i("sent binders");
        } catch (Throwable tr) {
            LOGGER.e("exception when call getInstalledPackages", tr);
        }
    }

    void sendBinderToManager() {
        sendBinderToManager(this);
    }

    private static void sendBinderToManager(Binder binder) {
        for (int userId : UserManagerApis.getUserIdsNoThrow()) {
            sendBinderToManager(binder, userId);
        }
    }

    static void sendBinderToManager(Binder binder, int userId) {
        sendBinderToManager(binder, userId, 1);
    }

    private static void sendBinderToManager(Binder binder, int userId, int attempt) {
        boolean success = sendBinderToUserApp(binder, MANAGER_APPLICATION_ID, userId);
        if (BinderSendRetry.shouldRetry(attempt, success)) {
            // The provider is not ready while the app is being updated. Never force-stop the app
            // here: that would also kill its receiver that restarts the server after an update.
            HandlerUtil.getMainHandler().postDelayed(
                    () -> sendBinderToManager(binder, userId, attempt + 1), BinderSendRetry.DELAY_MS);
        } else if (!success) {
            LOGGER.e("failed to send binder to %s in user %d after %d attempts", MANAGER_APPLICATION_ID, userId, attempt);
        } else if (attempt > 1) {
            LOGGER.i("retry succeeded");
        }
    }

    static boolean sendBinderToUserApp(Binder binder, String packageName, int userId) {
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
                    ActivityManagerApis.removeContentProviderExternal(name, token);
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
