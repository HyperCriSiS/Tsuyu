package rikka.shizuku.server.ops;

import android.content.ComponentName;
import android.content.pm.PackageManager;
import android.content.pm.PermissionInfo;
import android.system.Os;

/** Enabling and suspending apps through the package manager. */
public final class PackageShim {

    private static final String PACKAGE_MANAGER = "android.content.pm.IPackageManager";
    private static final String SHELL = "com.android.shell";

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

    public static final HiddenMethod SET_HIDDEN = new HiddenMethod("package", PACKAGE_MANAGER,
            "setApplicationHiddenSettingAsUser", "String,boolean,int");

    static final HiddenMethod GET_HIDDEN = new HiddenMethod("package", PACKAGE_MANAGER,
            "getApplicationHiddenSettingAsUser", "String,int");

    /** Android 13 added the calling package. */
    public static final HiddenMethod SET_COMPONENT = new HiddenMethod("package", PACKAGE_MANAGER,
            "setComponentEnabledSetting", "ComponentName,int,int,int,String", "ComponentName,int,int,int");

    // The kinds of components, each looked up with the flags as long since Android 13, before as int.
    static final HiddenMethod ACTIVITY_INFO = new HiddenMethod("package", PACKAGE_MANAGER,
            "getActivityInfo", "ComponentName,long,int", "ComponentName,int,int");
    static final HiddenMethod RECEIVER_INFO = new HiddenMethod("package", PACKAGE_MANAGER,
            "getReceiverInfo", "ComponentName,long,int", "ComponentName,int,int");
    static final HiddenMethod SERVICE_INFO = new HiddenMethod("package", PACKAGE_MANAGER,
            "getServiceInfo", "ComponentName,long,int", "ComponentName,int,int");
    static final HiddenMethod PROVIDER_INFO = new HiddenMethod("package", PACKAGE_MANAGER,
            "getProviderInfo", "ComponentName,long,int", "ComponentName,int,int");

    /** Takes an android.content.pm.IPackageDataObserver. */
    public static final HiddenMethod DELETE_CACHE = new HiddenMethod("package", PACKAGE_MANAGER,
            "deleteApplicationCacheFilesAsUser", "String,int,IPackageDataObserver");

    /** Android 8 added keepState. Kills the app as "pm clear" does. */
    public static final HiddenMethod CLEAR_DATA = new HiddenMethod("activity", "android.app.IActivityManager",
            "clearApplicationUserData", "String,boolean,IPackageDataObserver,int", "String,IPackageDataObserver,int");

    static final String[] INSTALL_EXISTING_SIGNATURES = {
            // Android 10: restricted permissions to allow
            "String,int,int,int,List",
            // Android 8: install flags and reason
            "String,int,int,int",
            // Android 7
            "String,int",
    };

    public static final HiddenMethod INSTALL_EXISTING = new HiddenMethod("package", PACKAGE_MANAGER,
            "installExistingPackageAsUser", INSTALL_EXISTING_SIGNATURES);

    /** Android 14 QPR2. Takes an android.os.IRemoteCallback and the user, -1 for all. */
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

    private static final HiddenMethod CHECK_STARTABLE = new HiddenMethod("package", PACKAGE_MANAGER,
            "checkPackageStartable", "String,int");

    /** Whether an install of the package is at work. False if the system does not tell. */
    public static boolean isBeingInstalled(String packageName, int userId) {
        try {
            CHECK_STARTABLE.call(packageName, userId);
            return false;
        } catch (Exception e) {
            return isFrozen(e);
        }
    }

    /** "Package ... is currently frozen!". The same exception stands for other reasons, too. */
    static boolean isFrozen(Exception e) {
        return e instanceof SecurityException && String.valueOf(e.getMessage()).contains("is currently frozen");
    }

    /** The names the system knows the shell and root by. */
    static String caller() {
        return Os.getuid() == 0 ? "root" : SHELL;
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

    /** PackageManager.MATCH_DISABLED_COMPONENTS and both kinds of direct boot, so that every component is found. */
    static final int ANY_COMPONENT = 0x200 | 0x40000 | 0x80000;

    /** Whether the app has an activity, receiver, service or provider of that name. */
    public static boolean hasComponent(ComponentName component, int userId) {
        for (HiddenMethod method : new HiddenMethod[]{ACTIVITY_INFO, RECEIVER_INFO, SERVICE_INFO, PROVIDER_INFO}) {
            try {
                Object flags = method.variant() == 0 ? (Object) (long) ANY_COMPONENT : (Object) ANY_COMPONENT;
                if (method.isSupported() && method.call(component, flags, userId) != null) {
                    return true;
                }
            } catch (Throwable ignored) {
            }
        }
        return false;
    }

    /** As "pm enable" and "pm disable" with a component. The state is a COMPONENT_ENABLED_STATE value. */
    public static void setComponentEnabled(ComponentName component, int state, int userId) throws Exception {
        if (SET_COMPONENT.variant() == 0) {
            SET_COMPONENT.call(component, state, 0, userId, "shell:" + Os.getuid());
        } else {
            SET_COMPONENT.call(component, state, 0, userId);
        }
    }

    /** As "pm hide" and "pm unhide". False if the app is not in that state afterwards. */
    public static boolean setHidden(String packageName, boolean hidden, int userId) throws Exception {
        // The system answers false also when the app already was in that state.
        return (Boolean) SET_HIDDEN.call(packageName, hidden, userId)
                || (GET_HIDDEN.isSupported() && (Boolean) GET_HIDDEN.call(packageName, userId) == hidden);
    }

    /** As "pm clear". Waits for the system. */
    public static boolean clearData(String packageName, int userId) throws Exception {
        SystemReply reply = new SystemReply(SystemReply.DATA_OBSERVER);
        boolean started = (Boolean) (CLEAR_DATA.variant() == 0
                ? CLEAR_DATA.call(packageName, false, reply.asInterface(), userId)
                : CLEAR_DATA.call(packageName, reply.asInterface(), userId));
        return started && reply.await(60) == 0;
    }

    /** As "pm clear --cache-only". Waits for the system. */
    public static boolean clearCache(String packageName, int userId) throws Exception {
        SystemReply reply = new SystemReply(SystemReply.DATA_OBSERVER);
        DELETE_CACHE.call(packageName, userId, reply.asInterface());
        return reply.await(60) == 0;
    }

    /** PackageManager.INSTALL_SUCCEEDED */
    static final int INSTALL_SUCCEEDED = 1;

    /** The arguments of installExistingPackageAsUser for a signature of {@link #INSTALL_EXISTING_SIGNATURES}. */
    static Object[] installExistingArgs(int variant, String packageName, int userId) {
        switch (variant) {
            case 0:
                return new Object[]{packageName, userId, 0, 0, null};
            case 1:
                return new Object[]{packageName, userId, 0, 0};
            default:
                return new Object[]{packageName, userId};
        }
    }

    /** As "pm install-existing". */
    public static boolean installExisting(String packageName, int userId) throws Exception {
        return (Integer) INSTALL_EXISTING.call(installExistingArgs(INSTALL_EXISTING.variant(), packageName, userId)) == INSTALL_SUCCEEDED;
    }

    /**
     * The system keeps a suspension for each name that made it, and only the same name lifts it. With root,
     * those that were made with the rights of adb are lifted as well.
     *
     * @return the packages the system refused
     */
    public static String[] setSuspended(String[] packageNames, boolean suspended, int userId) throws Exception {
        if (!suspended && Os.getuid() == 0) {
            SET_SUSPENDED.call(suspendArgs(SET_SUSPENDED.variant(), packageNames, false, SHELL, userId));
        }
        String[] refused = (String[]) SET_SUSPENDED.call(suspendArgs(SET_SUSPENDED.variant(), packageNames, suspended, caller(), userId));
        return refused == null ? new String[0] : refused;
    }
}
