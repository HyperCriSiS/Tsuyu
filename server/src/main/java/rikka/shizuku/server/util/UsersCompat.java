package rikka.shizuku.server.util;

import android.content.pm.UserInfo;
import android.os.IBinder;
import android.os.ServiceManager;
import android.util.Log;

import androidx.annotation.Nullable;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import rikka.hidden.compat.UserManagerApis;

/** The users of the device, profiles included. Android 18 takes fewer arguments than the versions before. */
public class UsersCompat {

    private static final String TAG = "ShizukuUsersCompat";

    /** @param userManager the binder of the service "user" to ask on versions the library does not know */
    @SuppressWarnings("unchecked")
    public static List<UserInfo> getUsers(IBinder userManager) throws Exception {
        try {
            return UserManagerApis.getUsers(true, true, true);
        } catch (NoSuchMethodError e) {
            Object service = Class.forName("android.os.IUserManager$Stub")
                    .getDeclaredMethod("asInterface", IBinder.class).invoke(null, userManager);
            Method method = find(service.getClass());
            return (List<UserInfo>) method.invoke(service, arguments(method));
        }
    }

    /** Only the main user if the system does not answer. */
    public static List<Integer> getUserIds() {
        List<Integer> ids = readUserIds();
        return ids == null ? Collections.singletonList(0) : ids;
    }

    /** Null if the system does not answer. */
    @Nullable
    public static List<Integer> readUserIds() {
        try {
            List<Integer> ids = new ArrayList<>();
            for (UserInfo user : getUsers(ServiceManager.getService("user"))) {
                ids.add(user.id);
            }
            return ids;
        } catch (Throwable tr) {
            Log.e(TAG, "getUsers failed", tr);
            return null;
        }
    }

    /** The method getUsers that takes nothing but switches. */
    static Method find(Class<?> service) throws NoSuchMethodException {
        for (Method method : service.getMethods()) {
            if (!method.getName().equals("getUsers")) continue;
            boolean switches = true;
            for (Class<?> type : method.getParameterTypes()) {
                switches &= type == boolean.class;
            }
            if (switches) return method;
        }
        throw new NoSuchMethodException("getUsers");
    }

    /** Each switch leaves out users that are not usable, such as one that is being removed. */
    static Object[] arguments(Method method) {
        Object[] arguments = new Object[method.getParameterTypes().length];
        Arrays.fill(arguments, true);
        return arguments;
    }
}
