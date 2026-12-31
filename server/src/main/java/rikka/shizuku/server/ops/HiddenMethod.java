package rikka.shizuku.server.ops;

import android.os.Build;
import android.os.IBinder;
import android.os.ServiceManager;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;

/**
 * A method of a system service whose parameters differ between Android versions. The server knows a
 * list of signatures and calls the method only if it has one of them: where Android changed it again,
 * the operation is reported as unsupported instead of guessing what the arguments mean.
 */
public final class HiddenMethod {

    private final String service;
    private final String type;
    private final String name;
    private final String[] signatures;
    private Method method;
    private int variant = -2;

    /**
     * @param service    the name the service is registered with, null for an interface the server
     *                   gets from another call, see {@link #callOn}
     * @param type       the class name of its interface
     * @param signatures the simple names of the parameter types, separated by commas
     */
    HiddenMethod(String service, String type, String name, String... signatures) {
        this.service = service;
        this.type = type;
        this.name = name;
        this.signatures = signatures;
    }

    /** The index of the first signature a method of that name has, -1 for none. */
    static int select(Class<?> type, String name, String... signatures) {
        for (int i = 0; i < signatures.length; i++) {
            if (find(type, name, signatures[i]) != null) {
                return i;
            }
        }
        return -1;
    }

    private static Method find(Class<?> type, String name, String signature) {
        for (Method method : type.getMethods()) {
            if (!method.getName().equals(name)) {
                continue;
            }
            StringBuilder sb = new StringBuilder();
            for (Class<?> parameter : method.getParameterTypes()) {
                sb.append(sb.length() == 0 ? "" : ",").append(parameter.getSimpleName());
            }
            if (signature.contentEquals(sb)) {
                return method;
            }
        }
        return null;
    }

    /** The index of the signature this Android version has, -1 if it has none of them. Asks no service. */
    public synchronized int variant() {
        if (variant == -2) {
            try {
                Class<?> cls = Class.forName(type);
                variant = select(cls, name, signatures);
                method = variant < 0 ? null : find(cls, name, signatures[variant]);
            } catch (Throwable tr) {
                variant = -1;
            }
        }
        return variant;
    }

    public boolean isSupported() {
        return variant() >= 0;
    }

    /** The binder as the hidden interface of that class name. */
    public static Object asInterface(String type, IBinder binder) throws Exception {
        // Before Android 8 this one interface was written by hand and has no Stub.
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O && type.equals("android.app.IActivityManager")) {
            return Class.forName("android.app.ActivityManagerNative").getMethod("asInterface", IBinder.class).invoke(null, binder);
        }
        return Class.forName(type + "$Stub").getMethod("asInterface", IBinder.class).invoke(null, binder);
    }

    /**
     * @param args the arguments for the signature {@link #variant} returned
     * @throws UnsupportedOperationException if this Android version has none of the signatures
     */
    public Object call(Object... args) throws Exception {
        return callOn(asInterface(type, ServiceManager.getService(service)), args);
    }

    /** As {@link #call}, on an object of the interface the server already holds. */
    public Object callOn(Object target, Object... args) throws Exception {
        if (!isSupported()) {
            throw new UnsupportedOperationException(name);
        }
        try {
            return method.invoke(target, args);
        } catch (InvocationTargetException e) {
            throw e.getCause() instanceof Exception ? (Exception) e.getCause() : e;
        }
    }
}
