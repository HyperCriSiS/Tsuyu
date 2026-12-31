package rikka.shizuku.server;

import static rikka.shizuku.TsuyuConstants.FLAG_DRY_RUN;
import static rikka.shizuku.TsuyuConstants.RESULT_FAILED;
import static rikka.shizuku.TsuyuConstants.RESULT_INVALID;
import static rikka.shizuku.TsuyuConstants.RESULT_OK;
import static rikka.shizuku.TsuyuConstants.RESULT_PARTIAL;
import static rikka.shizuku.TsuyuConstants.RESULT_UNSUPPORTED;

import android.content.ComponentName;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.os.RemoteException;
import android.os.Parcel;
import android.os.Binder;
import android.os.Build;
import android.os.Bundle;
import android.os.ParcelFileDescriptor;
import android.os.Process;
import android.system.Os;

import java.util.ArrayList;

import moe.shizuku.server.BuildConfig;
import moe.shizuku.server.ITsuyuEventListener;
import moe.shizuku.server.ITsuyuService;
import rikka.shizuku.server.util.UserHandleCompat;
import rikka.hidden.compat.ActivityManagerApis;
import rikka.hidden.compat.PackageManagerApis;
import rikka.shizuku.TsuyuConstants;
import rikka.shizuku.server.ops.AppOpsShim;
import rikka.shizuku.server.ops.InstallShim;
import rikka.shizuku.server.ops.PackageShim;
import rikka.shizuku.server.ops.SettingsShim;
import rikka.shizuku.server.util.Android17Compat;
import rikka.shizuku.server.util.Logger;

/** The Tsuyu extension of the Shizuku API. One binder for all apps, so every call checks its caller. */
final class TsuyuService extends ITsuyuService.Stub {

    private static final Logger LOGGER = new Logger("TsuyuService");

    /** How many packages one call may name. */
    static final int MAX_PACKAGES = 256;

    private final ShizukuService service;
    final EventStreams events;

    TsuyuService(ShizukuService service) {
        this.service = service;
        events = new EventStreams(service::mayListen);
    }

    @Override
    public boolean onTransact(int code, Parcel data, Parcel reply, int flags) throws RemoteException {
        int uid = Binder.getCallingUid();
        if (!service.isApp(uid)) return super.onTransact(code, data, reply, flags);
        CallLimit.CALLS.enter(uid);
        try {
            return super.onTransact(code, data, reply, flags);
        } finally {
            CallLimit.CALLS.leave(uid);
        }
    }

    /** Whether the server holds the permission, as root always. False also if that can't be told. */
    private static boolean has(String permission) {
        try {
            return Os.getuid() == 0 || Android17Compat.checkPermission(permission, Os.getuid()) == PackageManager.PERMISSION_GRANTED;
        } catch (Throwable tr) {
            return false;
        }
    }

    private static final String[] OPS = {"setAppEnabled", "setPackagesSuspended", "forceStop", "setAppHidden",
            "setComponentEnabled", "clearAppData", "clearAppCache", "setAppOpMode", "grantRuntimePermission",
            "revokeRuntimePermission", "putSetting", "installPackage", "uninstallPackage", "installExistingPackage"};

    /** How many APK files one install may have: the base and its splits. */
    static final int MAX_APKS = 64;

    /** How much one install may write. More than any app has, little enough to keep the storage safe. */
    static final long MAX_INSTALL_BYTES = 8L << 30;

    /** One install at a time, so that installs can't take every binder thread of the server. */
    private final java.util.concurrent.Semaphore installing = new java.util.concurrent.Semaphore(1);

    /** Whether this Android version has a known way to do the operation and the server may do it. */
    private static boolean supported(String op) {
        switch (op) {
            case "setAppEnabled":
                return PackageShim.SET_ENABLED.isSupported() && has("android.permission.CHANGE_COMPONENT_ENABLED_STATE");
            case "setPackagesSuspended":
                return PackageShim.SET_SUSPENDED.isSupported()
                        && has(Build.VERSION.SDK_INT >= 28 ? "android.permission.SUSPEND_APPS" : "android.permission.MANAGE_USERS");
            case "forceStop":
                return has("android.permission.FORCE_STOP_PACKAGES");
            case "setAppHidden":
                return PackageShim.SET_HIDDEN.isSupported() && has("android.permission.MANAGE_USERS");
            case "setComponentEnabled":
                // The system lets the shell switch single components only of test apps.
                return PackageShim.SET_COMPONENT.isSupported() && Os.getuid() == 0;
            case "clearAppData":
                return PackageShim.CLEAR_DATA.isSupported() && has("android.permission.CLEAR_APP_USER_DATA");
            case "clearAppCache":
                return PackageShim.DELETE_CACHE.isSupported() && has("android.permission.INTERNAL_DELETE_CACHE_FILES");
            case "installPackage":
                return InstallShim.CREATE_SESSION.isSupported() && has("android.permission.INSTALL_PACKAGES");
            case "uninstallPackage":
                return InstallShim.UNINSTALL.isSupported() && has("android.permission.DELETE_PACKAGES");
            case "installExistingPackage":
                return PackageShim.INSTALL_EXISTING.isSupported() && has("android.permission.INSTALL_PACKAGES");
            case "setAppOpMode":
                return AppOpsShim.SET_MODE.isSupported()
                        && has(Build.VERSION.SDK_INT >= 28 ? "android.permission.MANAGE_APP_OPS_MODES" : "android.permission.UPDATE_APP_OPS_STATS");
            case "grantRuntimePermission":
                return has("android.permission.GRANT_RUNTIME_PERMISSIONS");
            case "revokeRuntimePermission":
                return has("android.permission.REVOKE_RUNTIME_PERMISSIONS");
            case "putSetting":
                return has("android.permission.WRITE_SECURE_SETTINGS");
            default:
                return false;
        }
    }

    @Override
    public Bundle getCapabilities() {
        service.enforceTsuyu("getCapabilities", 0);
        ArrayList<String> ops = new ArrayList<>();
        for (String op : OPS) {
            if (supported(op)) {
                ops.add(op);
            }
        }
        Bundle res = new Bundle();
        res.putInt(TsuyuConstants.CAPABILITY_API_VERSION, TsuyuConstants.API_VERSION);
        res.putInt(TsuyuConstants.CAPABILITY_SDK, Build.VERSION.SDK_INT);
        res.putInt(TsuyuConstants.CAPABILITY_SERVER_BUILD, BuildConfig.MANAGER_VERSION_CODE);
        res.putStringArrayList(TsuyuConstants.CAPABILITY_OPS, ops);
        res.putInt(TsuyuConstants.CAPABILITY_SCOPES, service.callingScopes());
        boolean packages = EventStreams.isSupported(TsuyuConstants.EVENT_PACKAGES);
        // Without the permission the system reports only the changes of the server itself.
        boolean appOps = EventStreams.isSupported(TsuyuConstants.EVENT_APP_OPS) && has("android.permission.UPDATE_APP_OPS_STATS");
        res.putIntArray(TsuyuConstants.CAPABILITY_EVENTS, packages && appOps
                ? new int[]{TsuyuConstants.EVENT_PACKAGES, TsuyuConstants.EVENT_APP_OPS}
                : packages ? new int[]{TsuyuConstants.EVENT_PACKAGES}
                : appOps ? new int[]{TsuyuConstants.EVENT_APP_OPS} : new int[0]);
        return res;
    }

    @Override
    public Bundle getStartInfo() {
        service.enforceTsuyu("getStartInfo", 0);
        return service.startInfo();
    }

    private interface Op {

        /** @return a RESULT value */
        int run() throws Exception;
    }

    /**
     * The part all operations share, after the caller was checked. A dry run tells the same as
     * getCapabilities and as the call itself would.
     *
     * @param valid whether the arguments are accepted
     */
    private static int run(String name, int flags, boolean valid, Op op) {
        if (!valid) {
            return RESULT_INVALID;
        }
        if (!supported(name)) {
            return RESULT_UNSUPPORTED;
        }
        if ((flags & FLAG_DRY_RUN) != 0) {
            return RESULT_OK;
        }
        try {
            return op.run();
        } catch (Throwable tr) {
            LOGGER.w(tr, name);
            return RESULT_FAILED;
        }
    }

    /** The app an operation is for, null if it is not installed for the user or is Tsuyu itself, or the shell, which it runs as. */
    private static ApplicationInfo target(String packageName, int userId) {
        return target(packageName, 0, userId);
    }

    /** PackageManager.MATCH_UNINSTALLED_PACKAGES: also a hidden app and an app of the system removed for the user. */
    private static final int ANY_STATE = 0x2000;

    /** And PackageManager.MATCH_ANY_USER: also an app installed only for another user, or removed with its data kept. */
    private static final int ANY_USER = ANY_STATE | 0x400000;

    private static ApplicationInfo target(String packageName, int flags, int userId) {
        if (!isPackageName(packageName) || packageName.equals(ShizukuService.MANAGER_APPLICATION_ID)) {
            return null;
        }
        ApplicationInfo info = Android17Compat.getApplicationInfo(packageName, flags, userId);
        return info != null && isOfService(info.uid) ? null : info;
    }

    /** The shell keeps the grants of this server in its data, and the server runs as it. As root it keeps them there too. */
    static boolean isOfService(int uid) {
        return UserHandleCompat.getAppId(uid) == Process.SHELL_UID;
    }

    /** Whether the name can be a package, checked before the system is asked. */
    static boolean isPackageName(String name) {
        return name != null && name.length() <= 255 && name.matches("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)*");
    }

    /** Whether the sizes of the APK files are those of regular, readable files within the limit. */
    static boolean validSizes(long[] sizes) {
        long total = 0;
        for (long size : sizes) {
            if (size <= 0) {
                return false;
            }
            total += size;
        }
        return sizes.length > 0 && sizes.length <= MAX_APKS && total <= MAX_INSTALL_BYTES;
    }

    /** The sizes of the files, -1 for one that is no regular file, such as a pipe that never ends. */
    private static long[] sizes(ParcelFileDescriptor[] files) {
        long[] sizes = new long[files.length];
        for (int i = 0; i < files.length; i++) {
            try {
                android.system.StructStat stat = Os.fstat(files[i].getFileDescriptor());
                sizes[i] = android.system.OsConstants.S_ISREG(stat.st_mode) ? stat.st_size : -1;
            } catch (Throwable tr) {
                sizes[i] = -1;
            }
        }
        return sizes;
    }

    /** The result of a PackageInstaller status. */
    static int ofStatus(int status) {
        return status == 0 ? RESULT_OK : status == 4 /* STATUS_FAILURE_INVALID */ ? RESULT_INVALID : RESULT_FAILED;
    }

    @Override
    public int setAppEnabled(String packageName, boolean enabled, int userId, int flags) {
        service.enforceTsuyu("setAppEnabled", TsuyuConstants.SCOPE_PACKAGES, userId);
        return run("setAppEnabled", flags, target(packageName, userId) != null, () -> {
            PackageShim.setEnabled(packageName, enabled, userId);
            return RESULT_OK;
        });
    }

    @Override
    public int setPackagesSuspended(String[] packageNames, boolean suspended, int userId, int flags) {
        service.enforceTsuyu("setPackagesSuspended", TsuyuConstants.SCOPE_PACKAGES, userId);
        // Every name costs a call to the system.
        boolean valid = packageNames != null && packageNames.length > 0 && packageNames.length <= MAX_PACKAGES;
        for (int i = 0; valid && i < packageNames.length; i++) {
            valid = target(packageNames[i], userId) != null;
        }
        return run("setPackagesSuspended", flags, valid, () -> {
            int refused = PackageShim.setSuspended(packageNames, suspended, userId).length;
            return refused == 0 ? RESULT_OK : refused < packageNames.length ? RESULT_PARTIAL : RESULT_FAILED;
        });
    }

    @Override
    public int forceStop(String packageName, int userId, int flags) {
        service.enforceTsuyu("forceStop", TsuyuConstants.SCOPE_PACKAGES, userId);
        return run("forceStop", flags, target(packageName, userId) != null, () -> {
            ActivityManagerApis.forceStopPackage(packageName, userId);
            return RESULT_OK;
        });
    }

    @Override
    public int setAppHidden(String packageName, boolean hidden, int userId, int flags) {
        service.enforceTsuyu("setAppHidden", TsuyuConstants.SCOPE_PACKAGES, userId);
        // Shown again only if the app is installed for the user: hiding is not installing.
        return run("setAppHidden", flags, target(packageName, ANY_STATE, userId) != null,
                () -> PackageShim.setHidden(packageName, hidden, userId) && (hidden || target(packageName, userId) != null)
                        ? RESULT_OK : RESULT_FAILED);
    }

    @Override
    public int setComponentEnabled(String packageName, String className, int state, int userId, int flags) {
        service.enforceTsuyu("setComponentEnabled", TsuyuConstants.SCOPE_PACKAGES, userId);
        boolean valid = target(packageName, userId) != null && className != null && !className.isEmpty()
                && state >= PackageManager.COMPONENT_ENABLED_STATE_DEFAULT && state <= PackageManager.COMPONENT_ENABLED_STATE_DISABLED
                && PackageShim.hasComponent(new ComponentName(packageName, className), userId);
        return run("setComponentEnabled", flags, valid, () -> {
            PackageShim.setComponentEnabled(new ComponentName(packageName, className), state, userId);
            return RESULT_OK;
        });
    }

    @Override
    public int clearAppData(String packageName, int userId, int flags) {
        service.enforceTsuyu("clearAppData", TsuyuConstants.SCOPE_APP_DATA, userId);
        return run("clearAppData", flags, target(packageName, userId) != null,
                () -> PackageShim.clearData(packageName, userId) ? RESULT_OK : RESULT_FAILED);
    }

    @Override
    public int clearAppCache(String packageName, int userId, int flags) {
        service.enforceTsuyu("clearAppCache", TsuyuConstants.SCOPE_APP_DATA, userId);
        return run("clearAppCache", flags, target(packageName, userId) != null,
                () -> PackageShim.clearCache(packageName, userId) ? RESULT_OK : RESULT_FAILED);
    }

    @Override
    public int installPackage(String packageName, ParcelFileDescriptor[] apks, int userId, int flags) {
        try {
            service.enforceTsuyu("installPackage", TsuyuConstants.SCOPE_INSTALL, userId);
            boolean valid = isPackageName(packageName) && !packageName.equals(ShizukuService.MANAGER_APPLICATION_ID)
                    && apks != null && apks.length > 0 && apks.length <= MAX_APKS;
            for (int i = 0; valid && i < apks.length; i++) {
                valid = apks[i] != null;
            }
            valid = valid && validSizes(sizes(apks));
            // The calling app is the installer of record, so that it can update the app later.
            String[] callers = PackageManagerApis.getPackagesForUidNoThrow(Binder.getCallingUid()).toArray(new String[0]);
            String installer = callers.length > 0 ? callers[0] : null;
            return run("installPackage", flags, valid, () -> {
                if (!installing.tryAcquire()) {
                    return RESULT_FAILED;
                }
                try {
                    return ofStatus(InstallShim.install(packageName, apks, installer, userId));
                } finally {
                    installing.release();
                }
            });
        } finally {
            closeAll(apks);
        }
    }

    private static void closeAll(ParcelFileDescriptor[] files) {
        for (int i = 0; files != null && i < files.length; i++) {
            try {
                if (files[i] != null) files[i].close();
            } catch (Throwable ignored) {
            }
        }
    }

    @Override
    public int uninstallPackage(String packageName, int userId, int flags) {
        service.enforceTsuyu("uninstallPackage", TsuyuConstants.SCOPE_INSTALL, userId);
        boolean keepData = (flags & TsuyuConstants.FLAG_KEEP_DATA) != 0;
        ApplicationInfo ai = target(packageName, userId);
        return run("uninstallPackage", flags, ai != null, () -> ofStatus(InstallShim.uninstall(packageName, keepData,
                (ai.flags & ApplicationInfo.FLAG_SYSTEM) != 0, userId)));
    }

    @Override
    public int installExistingPackage(String packageName, int userId, int flags) {
        service.enforceTsuyu("installExistingPackage", TsuyuConstants.SCOPE_INSTALL, userId);
        return run("installExistingPackage", flags, target(packageName, ANY_USER, userId) != null,
                () -> PackageShim.installExisting(packageName, userId) ? RESULT_OK : RESULT_FAILED);
    }

    @Override
    public int setAppOpMode(String op, String packageName, int userId, int mode, int flags) {
        service.enforceTsuyu("setAppOpMode", TsuyuConstants.SCOPE_APP_OPS, userId);
        ApplicationInfo ai = target(packageName, userId);
        int code = -1;
        try {
            code = op == null ? -1 : AppOpsShim.code(op);
        } catch (Throwable tr) {
            LOGGER.w(tr, "setAppOpMode");
        }
        // MODE_FOREGROUND came with Android 10.
        boolean valid = ai != null && code >= 0 && mode >= 0 && mode <= (Build.VERSION.SDK_INT >= 29 ? 4 : 3);
        int opCode = code;
        return run("setAppOpMode", flags, valid, () -> {
            AppOpsShim.setMode(opCode, ai.uid, packageName, mode);
            return RESULT_OK;
        });
    }

    /**
     * No app may hand out the permission that stands for a grant of Tsuyu. Only runtime permissions are
     * meant: others, as WRITE_SECURE_SETTINGS, reach far beyond this scope and take the scope of the shell.
     */
    private boolean validPermission(String packageName, String permission, int userId) {
        return permission != null && !permission.equals(ServerConstants.PERMISSION) && target(packageName, userId) != null
                && ((service.callingScopes() & TsuyuConstants.SCOPE_SHELL) != 0 || PackageShim.isRuntimePermission(permission));
    }

    @Override
    public int grantRuntimePermission(String packageName, String permission, int userId, int flags) {
        service.enforceTsuyu("grantRuntimePermission", TsuyuConstants.SCOPE_PERMISSIONS, userId);
        return run("grantRuntimePermission", flags, validPermission(packageName, permission, userId), () -> {
            Android17Compat.grantRuntimePermission(packageName, permission, userId);
            return RESULT_OK;
        });
    }

    @Override
    public int revokeRuntimePermission(String packageName, String permission, int userId, int flags) {
        service.enforceTsuyu("revokeRuntimePermission", TsuyuConstants.SCOPE_PERMISSIONS, userId);
        return run("revokeRuntimePermission", flags, validPermission(packageName, permission, userId), () -> {
            Android17Compat.revokeRuntimePermission(packageName, permission, userId);
            return RESULT_OK;
        });
    }

    @Override
    public int putSetting(String namespace, String key, String value, int userId, int flags) {
        service.enforceTsuyu("putSetting", TsuyuConstants.SCOPE_SETTINGS, userId);
        String accepted = SettingsShim.accepted(namespace, key, value);
        return run("putSetting", flags, accepted != null, () -> {
            SettingsShim.putGlobal(key, accepted, userId);
            return RESULT_OK;
        });
    }

    @Override
    public int addEventListener(int stream, ITsuyuEventListener listener) {
        if (stream == TsuyuConstants.EVENT_PACKAGES) {
            service.enforceTsuyu("addEventListener:packages", TsuyuConstants.SCOPE_EVENT_PACKAGES);
        } else if (stream == TsuyuConstants.EVENT_APP_OPS) {
            service.enforceTsuyu("addEventListener:appops", TsuyuConstants.SCOPE_EVENT_APP_OPS);
        } else {
            service.enforceTsuyu("addEventListener", 0);
        }
        return events.add(stream, Binder.getCallingUid(), listener);
    }

    @Override
    public void removeEventListener(int stream, ITsuyuEventListener listener) {
        service.enforceTsuyu("removeEventListener", 0);
        if (listener != null) {
            events.remove(stream, listener.asBinder());
        }
    }
}
