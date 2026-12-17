package rikka.shizuku.server.ops;

import android.content.pm.PackageManager;
import android.content.pm.PermissionInfo;
import android.system.Os;

/** Enabling and suspending apps through the package manager. */
public final class PackageShim {

    private static final String PACKAGE_MANAGER = "android.content.pm.IPackageManager";

    public static final HiddenMethod SET_ENABLED = new HiddenMethod("package", PACKAGE_MANAGER,
            "setApplicationEnabledSetting", "String,int,int,int,String");

    static final String[] SUSPEND_SIGNATURES = {
            // Android 15: the suspending package and its user
            "String[],boolean,PersistableBundle,PersistableBundle,SuspendDialogInfo,int,String,int,int",
            // Android 14 QPR2: flags
            "String[],boolean,PersistableBundle,PersistableBundle,SuspendDialogInfo,int,String,int",
            // Android 10
            "String[],boolean,PersistableBundle,PersistableBundle,SuspendDialogInfo,String,int",
            // Android 9: a dialog message
            "String[],boolean,PersistableBundle,PersistableBundle,String,String,int",
            // Android 7
            "String[],boolean,int",
    };

    public static final HiddenMethod SET_SUSPENDED = new HiddenMethod("package", PACKAGE_MANAGER,
            "setPackagesSuspendedAsUser", SUSPEND_SIGNATURES);

    /** Android 14. Takes an android.os.IRemoteCallback and the user, -1 for all. */
    public static final HiddenMethod WATCH = new HiddenMethod("package", PACKAGE_MANAGER,
            "registerPackageMonitorCallback", "IRemoteCallback,int");

    public static final HiddenMethod UNWATCH = new HiddenMethod("package", PACKAGE_MANAGER,
            "unregisterPackageMonitorCallback", "IRemoteCallback");

    /** Android 11 moved it to the permission manager. Takes the permission, the calling package and flags. */
    public static final HiddenMethod PERMISSION_INFO = new HiddenMethod("permissionmgr", "android.permission.IPermissionManager",
            "getPermissionInfo", "String,String,int");

    /** Before Android 8 without the calling package. */
    public static final HiddenMethod PERMISSION_INFO_LEGACY = new HiddenMethod("package", PACKAGE_MANAGER,
            "getPermissionInfo", "String,String,int", "String,int");

    private PackageShim() {
    }

    /** The names the system knows the shell and root by. */
    private static String caller() {
        return Os.getuid() == 0 ? "root" : "com.android.shell";
    }

    /** As "pm enable" and "pm disable-user". */
    public static void setEnabled(String packageName, boolean enabled, int userId) throws Exception {
        int state = enabled ? PackageManager.COMPONENT_ENABLED_STATE_ENABLED : PackageManager.COMPONENT_ENABLED_STATE_DISABLED_USER;
        SET_ENABLED.call(packageName, state, 0, userId, "shell:" + Os.getuid());
    }

    /** The arguments of setPackagesSuspendedAsUser for a signature of {@link #SUSPEND_SIGNATURES}. No extras, no dialog. */
    static Object[] suspendArgs(int variant, String[] packageNames, boolean suspended, String caller, int userId) {
        switch (variant) {
            case 0:
                return new Object[]{packageNames, suspended, null, null, null, 0, caller, 0, userId};
            case 1:
                return new Object[]{packageNames, suspended, null, null, null, 0, caller, userId};
            case 2:
            case 3:
                return new Object[]{packageNames, suspended, null, null, null, caller, userId};
            default:
                return new Object[]{packageNames, suspended, userId};
        }
    }

    /** Whether a protection level is that of a runtime permission, the kind the user grants in the settings. */
    static boolean isRuntime(int protectionLevel) {
        return (protectionLevel & PermissionInfo.PROTECTION_MASK_BASE) == PermissionInfo.PROTECTION_DANGEROUS;
    }

    /** False for signature, privileged and development permissions, and if that can't be told. */
    public static boolean isRuntimePermission(String permission) {
        try {
            HiddenMethod method = PERMISSION_INFO.isSupported() ? PERMISSION_INFO : PERMISSION_INFO_LEGACY;
            PermissionInfo info = (PermissionInfo) (method.variant() == 1
                    ? method.call(permission, 0) : method.call(permission, "com.android.shell", 0));
            return info != null && isRuntime(info.protectionLevel);
        } catch (Throwable tr) {
            return false;
        }
    }

    /** @return the packages the system refused */
    public static String[] setSuspended(String[] packageNames, boolean suspended, int userId) throws Exception {
        String[] refused = (String[]) SET_SUSPENDED.call(suspendArgs(SET_SUSPENDED.variant(), packageNames, suspended, caller(), userId));
        return refused == null ? new String[0] : refused;
    }
}
