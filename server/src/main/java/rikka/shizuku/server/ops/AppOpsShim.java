package rikka.shizuku.server.ops;

import android.app.AppOpsManager;

import java.lang.reflect.InvocationTargetException;

/** App ops by name: their numbers change between Android versions. */
public final class AppOpsShim {

    public static final HiddenMethod SET_MODE = new HiddenMethod("appops", "com.android.internal.app.IAppOpsService",
            "setMode", "int,int,String,int");

    /** Takes the number of the op, a package or null for all, and a com.android.internal.app.IAppOpsCallback. */
    public static final HiddenMethod WATCH_MODE = new HiddenMethod("appops", "com.android.internal.app.IAppOpsService",
            "startWatchingMode", "int,String,IAppOpsCallback");

    /** Ends every watch of the com.android.internal.app.IAppOpsCallback. */
    public static final HiddenMethod STOP_WATCHING_MODE = new HiddenMethod("appops", "com.android.internal.app.IAppOpsService",
            "stopWatchingMode", "IAppOpsCallback");

    private AppOpsShim() {
    }

    /** The method of AppOpsManager that knows the name: public names start with "android:", the others are as "appops" prints them. */
    static String lookup(String op) {
        return op.startsWith("android:") ? "strOpToOp" : "strDebugOpToOp";
    }

    /**
     * The number of the op on this device.
     *
     * @throws IllegalArgumentException for a name the device does not know
     */
    public static int code(String op) throws Exception {
        try {
            return (int) AppOpsManager.class.getMethod(lookup(op), String.class).invoke(null, op);
        } catch (InvocationTargetException e) {
            throw new IllegalArgumentException(op, e.getCause());
        }
    }

    public static void setMode(int code, int uid, String packageName, int mode) throws Exception {
        SET_MODE.call(code, uid, packageName, mode);
    }

    /** How many ops the device has: their numbers go from 0 up to this. */
    public static int count() throws Exception {
        return AppOpsManager.class.getField("_NUM_OP").getInt(null);
    }

    /** The name of the op as "appops" prints it and as {@link #code} takes it. */
    public static String name(int code) throws Exception {
        return (String) AppOpsManager.class.getMethod("opToName", int.class).invoke(null, code);
    }
}
