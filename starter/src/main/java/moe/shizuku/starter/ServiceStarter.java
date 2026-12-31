package moe.shizuku.starter;

import android.content.IContentProvider;
import android.os.Binder;
import android.os.Build;
import android.os.Bundle;
import android.os.IBinder;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import android.util.Pair;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.UnsupportedEncodingException;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

import moe.shizuku.api.BinderContainer;
import moe.shizuku.starter.util.IContentProviderCompat;
import rikka.hidden.compat.ActivityManagerApis;
import rikka.shizuku.ShizukuApiConstants;
import rikka.shizuku.starter.BuildConfig;
import rikka.shizuku.server.UserService;

public class ServiceStarter {

    private static final String TAG = "ShizukuServiceStarter";

    private static final String EXTRA_BINDER = "moe.shizuku.privileged.api.intent.extra.BINDER";

    public static final String DEBUG_ARGS;

    static {
        int sdk = Build.VERSION.SDK_INT;
        if (sdk >= 30) {
            DEBUG_ARGS = "-Xcompiler-option" + " --debuggable" +
                    " -XjdwpProvider:adbconnection" +
                    " -XjdwpOptions:suspend=n,server=y";
        } else if (sdk >= 28) {
            DEBUG_ARGS = "-Xcompiler-option" + " --debuggable" +
                    " -XjdwpProvider:internal" +
                    " -XjdwpOptions:transport=dt_android_adb,suspend=n,server=y";
        } else {
            DEBUG_ARGS = "-Xcompiler-option" + " --debuggable" +
                    " -agentlib:jdwp=transport=dt_android_adb,suspend=n,server=y";
        }
    }

    /**
     * Environment variable that carries the record id of a user service process.
     * Unlike the command line, the environment survives the rename to the nice name,
     * so the server can find the process of a record. The id is no secret: every process
     * of the same uid can read the environment and the command line of another.
     */
    public static final String TOKEN_ENV = "SHIZUKU_USER_SERVICE_TOKEN";

    // The token is what attaches a service to its record, so it goes to the standard input of the
    // process, written by a shell builtin that shows on no command line.
    private static final String USER_SERVICE_CMD_FORMAT = "echo '%s' | CLASSPATH='%s' " + TOKEN_ENV + "='%s' %s%s /system/bin " +
            "--nice-name='%s' moe.shizuku.starter.ServiceStarter " +
            "--manager='%s' --package='%s' --class='%s' --uid=%d%s &";

    // The same with everything but the process name on the standard input, next to the token, see needsShortCommand().
    private static final String SHORT_USER_SERVICE_CMD_FORMAT = "echo '%s' | CLASSPATH='%s' " + TOKEN_ENV + "='%s' %s%s /system/bin " +
            "--nice-name='%s' moe.shizuku.starter.ServiceStarter &";

    // What the process name may take of the short command line, in bytes. The rest is about 90.
    private static final int MAX_PACKAGE_BYTES = 64;
    private static final int MAX_SUFFIX_BYTES = 40;

    // DeathRecipient will automatically be unlinked when all references to the
    // binder is dropped, so we hold the reference here.
    @SuppressWarnings("FieldCanBeLocal")
    private static IBinder shizukuBinder;

    /** Between single quotes, what an app chose stays one word of the command, whatever is in it. */
    private static String escape(String value) {
        return value.replace("'", "'\\''");
    }

    /**
     * The media encoders of Samsung end a process whose command line is longer than about 256 bytes. The new name does not
     * make it shorter: the kernel keeps the length it had at the start. Seen up to Android 13, fine from Android 14 on.
     */
    public static boolean needsShortCommand(String manufacturer, int sdk) {
        return "samsung".equalsIgnoreCase(manufacturer) && sdk <= 33;
    }

    private static String encode(String value) {
        try {
            return URLEncoder.encode(value, "UTF-8");
        } catch (UnsupportedEncodingException e) {
            throw new AssertionError(e);
        }
    }

    /** The start of the value that takes at most this many bytes. */
    private static String limit(String value, int maxBytes) {
        while (value.getBytes(StandardCharsets.UTF_8).length > maxBytes) {
            value = value.substring(0, value.offsetByCodePoints(value.length(), -1));
        }
        return value;
    }

    public static String shortCommandForUserService(String appProcess, String managerApkPath, String managerPackageName, String id, String token, String packageName, String classname, String processNameSuffix, int callingUid, boolean debug) {
        List<String> details = new ArrayList<>(Arrays.asList("--token=" + token, "--manager=" + managerPackageName,
                "--package=" + packageName, "--class=" + classname, "--uid=" + callingUid));
        if (debug) details.add("--debug-name=" + packageName + ":" + processNameSuffix);

        StringBuilder line = new StringBuilder();
        for (String detail : details) {
            // Leaves nothing that means something to a shell, and no space.
            line.append(line.length() == 0 ? "" : " ").append(encode(detail));
        }
        String processName = limit(packageName, MAX_PACKAGE_BYTES) + ":" + limit(String.valueOf(processNameSuffix), MAX_SUFFIX_BYTES);
        return String.format(Locale.ENGLISH, SHORT_USER_SERVICE_CMD_FORMAT,
                line, managerApkPath, id, appProcess, debug ? (" " + DEBUG_ARGS) : "", escape(processName));
    }

    /** The arguments that came with a short command, or null without them. */
    static String[] readDetails(InputStream in) {
        try {
            String line = new BufferedReader(new InputStreamReader(in)).readLine();
            if (line == null) return null;
            String[] details = line.split(" ");
            for (int i = 0; i < details.length; i++) {
                details[i] = URLDecoder.decode(details[i], "UTF-8");
            }
            return details;
        } catch (IOException | IllegalArgumentException e) {
            Log.e(TAG, "unable to read what to start", e);
            return null;
        }
    }

    public static String commandForUserService(String appProcess, String managerApkPath, String managerPackageName, String id, String token, String packageName, String classname, String processNameSuffix, int callingUid, boolean debug) {
        String processName = escape(String.format("%s:%s", packageName, processNameSuffix));
        return String.format(Locale.ENGLISH, USER_SERVICE_CMD_FORMAT,
                token, managerApkPath, id, appProcess, debug ? (" " + DEBUG_ARGS) : "",
                processName,
                managerPackageName, packageName, escape(classname), callingUid, debug ? (" --debug-name='" + processName + "'") : "");
    }

    private static String managerPackageName = BuildConfig.MANAGER_APPLICATION_ID;

    public static void main(String[] args) {
        if (Looper.getMainLooper() == null) {
            Looper.prepareMainLooper();
        }

        if (args.length == 0) {
            args = readDetails(System.in);
            if (args == null) {
                Log.e(TAG, "started without telling what to start, exiting");
                System.exit(1);
                return;
            }
        }

        for (String arg : args) {
            if (arg.startsWith("--manager=")) {
                managerPackageName = arg.substring("--manager=".length());
            }
        }

        IBinder service;
        String token;

        UserService.setTag(TAG);
        Pair<IBinder, String> result = UserService.create(args);

        if (result == null) {
            System.exit(1);
            return;
        }

        service = result.first;
        token = result.second;

        if (!sendBinder(service, token)) {
            System.exit(1);
        }

        Looper.loop();
        System.exit(0);

        Log.i(TAG, "service exited");
    }

    private static boolean sendBinder(IBinder binder, String token) {
        for (int attempt = 1; ; attempt++) {
            if (trySendBinder(binder, token)) {
                return true;
            }
            long delay = HandshakeRetry.delayMillis(attempt);
            if (delay < 0) {
                Log.e(TAG, String.format("giving up after %d attempts, exiting", attempt));
                return false;
            }
            Log.w(TAG, String.format("attempt %d failed, trying again in %d ms", attempt, delay));
            SystemClock.sleep(delay);
        }
    }

    private static boolean trySendBinder(IBinder binder, String token) {
        String name = managerPackageName + ".shizuku";
        int userId = 0;
        IContentProvider provider = null;

        try {
            provider = ActivityManagerApis.getContentProviderExternal(name, userId, null, name);
            if (provider == null) {
                Log.e(TAG, String.format("provider is null %s %d", name, userId));
                return false;
            }
            if (!provider.asBinder().pingBinder()) {
                Log.e(TAG, String.format("provider is dead %s %d", name, userId));
                return false;
            }

            Bundle extra = new Bundle();
            extra.putParcelable(EXTRA_BINDER, new BinderContainer(binder));
            extra.putString(ShizukuApiConstants.USER_SERVICE_ARG_TOKEN, token);

            Bundle reply = IContentProviderCompat.call(provider, null, null, name, "sendUserService", null, extra);

            if (reply != null) {
                reply.setClassLoader(BinderContainer.class.getClassLoader());

                Log.i(TAG, String.format("send binder to %s in user %d", managerPackageName, userId));
                BinderContainer container = reply.getParcelable(EXTRA_BINDER);

                if (container != null && container.binder != null && container.binder.pingBinder()) {
                    shizukuBinder = container.binder;
                    shizukuBinder.linkToDeath(() -> {
                        Log.i(TAG, "exiting...");
                        System.exit(0);
                    }, 0);
                    return true;
                } else {
                    Log.w(TAG, "server binder not received");
                }
            }

            return false;
        } catch (Throwable tr) {
            Log.e(TAG, String.format("failed send binder to %s in user %d", managerPackageName, userId), tr);
            return false;
        } finally {
            if (provider != null) {
                try {
                    ActivityManagerApis.removeContentProviderExternal(name, null);
                } catch (Throwable tr) {
                    Log.w(TAG, "removeContentProviderExternal", tr);
                }
            }
        }
    }
}
