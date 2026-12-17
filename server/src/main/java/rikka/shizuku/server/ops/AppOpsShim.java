package rikka.shizuku.server.ops;

import android.app.AppOpsManager;

import java.lang.reflect.InvocationTargetException;

/** App ops by name: their numbers change between Android versions. */
public final class AppOpsShim {

    public static final HiddenMethod SET_MODE = new HiddenMethod("appops", "com.android.internal.app.IAppOpsService",
            "setMode", "int,int,String,int");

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
}
