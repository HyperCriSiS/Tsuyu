package rikka.shizuku.server;

import static rikka.shizuku.TsuyuConstants.FLAG_DRY_RUN;
import static rikka.shizuku.TsuyuConstants.RESULT_FAILED;
import static rikka.shizuku.TsuyuConstants.RESULT_INVALID;
import static rikka.shizuku.TsuyuConstants.RESULT_OK;
import static rikka.shizuku.TsuyuConstants.RESULT_PARTIAL;
import static rikka.shizuku.TsuyuConstants.RESULT_UNSUPPORTED;

import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.os.Binder;
import android.os.Build;
import android.os.Bundle;
import android.system.Os;

import java.util.ArrayList;

import moe.shizuku.server.BuildConfig;
import moe.shizuku.server.ITsuyuEventListener;
import moe.shizuku.server.ITsuyuService;
import rikka.hidden.compat.ActivityManagerApis;
import rikka.shizuku.TsuyuConstants;
import rikka.shizuku.server.ops.AppOpsShim;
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

    /** Whether the server holds the permission, as root always. False also if that can't be told. */
    private static boolean has(String permission) {
        try {
            return Os.getuid() == 0 || Android17Compat.checkPermission(permission, Os.getuid()) == PackageManager.PERMISSION_GRANTED;
        } catch (Throwable tr) {
            return false;
        }
    }

    private static final String[] OPS = {"setAppEnabled", "setPackagesSuspended", "forceStop", "setAppOpMode",
            "grantRuntimePermission", "revokeRuntimePermission", "putSetting"};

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

    /** The app an operation is for, null if it is not installed for the user or is Tsuyu itself. */
    private static ApplicationInfo target(String packageName, int userId) {
        if (packageName == null || packageName.equals(ShizukuService.MANAGER_APPLICATION_ID)) {
            return null;
        }
        return Android17Compat.getApplicationInfo(packageName, 0, userId);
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
