package moe.shizuku.apicheck;

import static rikka.shizuku.TsuyuConstants.*;

import android.annotation.SuppressLint;
import android.app.AppOpsManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.content.SharedPreferences;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.os.Binder;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.Parcel;
import android.os.ParcelFileDescriptor;
import android.os.Process;
import android.os.RemoteException;
import android.provider.Settings;
import android.util.Log;

import java.io.File;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.function.IntSupplier;

import moe.shizuku.api.BinderContainer;
import moe.shizuku.server.ITsuyuEventListener;
import rikka.shizuku.Shizuku;
import rikka.shizuku.ShizukuBinderWrapper;
import rikka.shizuku.ShizukuProvider;
import rikka.shizuku.SystemServiceHelper;
import rikka.shizuku.Tsuyu;
import rikka.shizuku.TsuyuConstants;

/**
 * Calls the service the way apps do, against the target app. {@link #runAll} is for the test on the emulator.
 * {@link #runForUser} is the quick test on a phone in use: it touches no other app, leaves out what says nothing
 * about the phone, and puts everything back at the end.
 */
public class Checks {

    /** What a check is about. In the order of the screen. */
    public enum Group {
        SERVICE, RIGHTS, USER_SERVICE, COMMANDS,
        EXTENSION, INSTALL, STATES, COMPONENTS, HIDE, APP_OPS, PERMISSIONS, DATA, CACHE, SETTINGS, EVENTS;

        /** Those that only Tsuyu offers. */
        static final EnumSet<Group> OF_TSUYU = EnumSet.range(EXTENSION, EVENTS);
    }

    public enum Status { PASSED, FAILED, NOT_OFFERED }

    public interface Output {
        void check(Group group, Status status, String line);

        /** Something that is no check. */
        void note(String line);
    }

    private interface Step {
        void run() throws Exception;
    }

    static final String TARGET = "moe.shizuku.apicheck.target";
    private static final String TARGET_RECEIVER = "moe.shizuku.apicheck.TargetReceiver";
    private static final String MANAGER = "moe.shizuku.privileged.api";
    /** A harmless app that ships with Android. */
    private static final String SYSTEM_APP = "com.android.egg";
    private static final String ANIMATION = "animator_duration_scale";
    /** What only the app of Tsuyu may call: from getApplications to proveServer, attachUserService, and exit, which would end the service. */
    private static final int[] MANAGER_CALLS = {10001, 10002, 10003, 10004, 10010, 10011, 10020, 10021, 10030, 10031,
            IBinder.FIRST_CALL_TRANSACTION + 101, IBinder.FIRST_CALL_TRANSACTION + 100};
    /** What a quick test has not put back yet. */
    private static final String LEFT = "left";

    private final Context context;
    private final Output output;
    private final File apk;
    private final int user = Process.myUid() / 100000;
    private final Shizuku.UserServiceArgs plain;
    private final Shizuku.UserServiceArgs daemon;
    private boolean all;
    private volatile boolean canceled;
    private Group group = Group.SERVICE;
    private ArrayList<String> ops = new ArrayList<>();
    private final LinkedBlockingQueue<IBinder> bound = new LinkedBlockingQueue<>();
    private final ServiceConnection connection = new ServiceConnection() {
        @Override
        public void onServiceConnected(ComponentName name, IBinder service) {
            bound.add(service);
        }

        @Override
        public void onServiceDisconnected(ComponentName name) {
        }
    };

    /** @param apk the APK of the target flavor */
    Checks(Context context, File apk, Output output) {
        this.context = context;
        this.apk = apk;
        this.output = output;
        plain = userService("plain", false);
        daemon = userService("daemon", true);
    }

    /**
     * Every check, in the order the test on the emulator expects.
     *
     * @param accessOnly ends after the checks that say what access there is, and changes nothing
     * @param daemonLeft the user service left at the end outlives this app. With accessOnly, a command does too
     */
    void runAll(boolean accessOnly, boolean daemonLeft) {
        all = true;
        try {
            service();
            extension();
            if (accessOnly) {
                if (daemonLeft) {
                    leave(daemon);
                    newProcess("sh", "-c", "sleep 6666 &");
                }
                return;
            }
            install();
            components();
            states();
            appOps();
            animation();
            permissions();
            hide();
            cache();
            data();
            uninstall();
            systemApp();
            otherUser();
            waitingCommands();
            endedUserService();
            sharedUserService();
            forgedService();
            userServices();
            namedUserService();
            brokenUserService();
            leave(daemonLeft ? daemon : plain);
        } catch (Throwable tr) {
            check("no exception", false, Log.getStackTraceString(tr));
        }
    }

    /** For the test on the emulator: the plain one has to end with the process of the checker, the daemon with its access. */
    private void leave(Shizuku.UserServiceArgs service) throws InterruptedException {
        check("user service left unbound", CheckUserService.pid(bind(service)) > 0, service);
        Shizuku.unbindUserService(service, connection, false);
    }

    /** The quick test. What fails in one group does not keep the others from running. */
    @SuppressLint("ApplySharedPref")
    void runForUser() {
        if (leftBehind(context)) cleanUp();
        left().edit().putBoolean(LEFT, true).commit();
        boolean tsuyu = Tsuyu.isAvailable();
        try {
            step(Group.SERVICE, this::service);
            step(Group.RIGHTS, this::rights);
            step(Group.USER_SERVICE, this::userServices);
            step(Group.COMMANDS, this::commands);
            if (!tsuyu) {
                for (Group group : Group.OF_TSUYU) output.check(group, Status.NOT_OFFERED, "Tsuyu extension -> not part of this service");
                return;
            }
            step(Group.EXTENSION, this::extension);
            step(Group.INSTALL, this::install);
            // The others need it.
            if (installed()) {
                step(Group.COMPONENTS, this::components);
                step(Group.STATES, this::states);
                step(Group.APP_OPS, this::appOps);
                step(Group.SETTINGS, this::animation);
                step(Group.PERMISSIONS, this::permissions);
                step(Group.HIDE, this::hide);
                step(Group.CACHE, this::cache);
                step(Group.DATA, this::data);
                step(Group.INSTALL, this::uninstall);
            }
        } finally {
            if (!Shizuku.pingBinder()) output.check(Group.SERVICE, Status.FAILED, "service at the end -> gone");
            cleanUp();
            if (leftBehind(context)) output.check(Group.INSTALL, Status.FAILED, "everything put back at the end -> not yet");
        }
    }

    /** Ends the quick test early. It still puts everything back. */
    void cancel() {
        canceled = true;
    }

    boolean isCanceled() {
        return canceled;
    }

    private void step(Group group, Step step) {
        // Without the service everything else fails, and that says nothing.
        if (canceled || !Shizuku.pingBinder()) return;
        this.group = group;
        try {
            step.run();
        } catch (Throwable tr) {
            // The first lines say what happened, the others only how this app got there.
            String[] trace = Log.getStackTraceString(tr).split("\n");
            if (!canceled) output.check(this.group, Status.FAILED, "no exception -> " + String.join("\n", Arrays.copyOf(trace, Math.min(trace.length, 6))));
        }
    }

    private SharedPreferences left() {
        return context.getSharedPreferences(LEFT, Context.MODE_PRIVATE);
    }

    /** Whether a quick test was cut off before it could put everything back. */
    static boolean leftBehind(Context context) {
        return context.getSharedPreferences(LEFT, Context.MODE_PRIVATE).contains(LEFT);
    }

    /** Puts back what the quick test changed. As long as that fails, {@link #leftBehind} stays true. */
    @SuppressLint("ApplySharedPref")
    void cleanUp() {
        SharedPreferences left = left();
        String animation = left.getString(ANIMATION, null);
        quietly(() -> Tsuyu.setAppHidden(TARGET, false, user, 0));
        quietly(() -> Tsuyu.uninstallPackage(TARGET, user, 0));
        if (animation != null) {
            // By a command, because the service cannot take away a value that was not there before.
            quietly(() -> CheckUserService.run(bind(plain), animation.isEmpty()
                    ? "settings delete global " + ANIMATION : "settings put global " + ANIMATION + " " + animation));
            if (!animation.equals(animationScale())) quietly(() -> Tsuyu.putSetting(SETTING_NAMESPACE_GLOBAL, ANIMATION, animation, user, 0));
        }
        quietly(() -> Shizuku.unbindUserService(plain, connection, true));
        quietly(() -> Shizuku.unbindUserService(daemon, connection, true));
        if (!known() && (animation == null || animation.equals(animationScale())) && Shizuku.pingBinder()) left.edit().clear().commit();
    }

    private static void quietly(Step step) {
        try {
            step.run();
        } catch (Throwable tr) {
            Log.w("TsuyuCheck", "clean up", tr);
        }
    }

    /** Empty if it was never set. */
    private String animationScale() {
        String scale = Settings.Global.getString(context.getContentResolver(), ANIMATION);
        return scale == null ? "" : scale;
    }

    private void check(String name, boolean ok, Object detail) {
        check(name, ok ? Status.PASSED : Status.FAILED, detail);
    }

    private void check(String name, Status status, Object detail) {
        if (canceled) throw new CancellationException();
        output.check(group, status, name + " -> " + detail);
    }

    /** For an operation the device does not support, every call has to answer RESULT_UNSUPPORTED instead. */
    private void result(String name, int expected, int actual) {
        boolean offered = ops.isEmpty() || ops.contains(name.split(" ")[0]) || expected == RESULT_INVALID;
        boolean ok = actual == (offered ? expected : RESULT_UNSUPPORTED);
        check(name, !ok ? Status.FAILED : offered ? Status.PASSED : Status.NOT_OFFERED, "result " + actual);
    }

    private boolean installed() {
        return installed(TARGET);
    }

    /** Whether the target is there, also when it is hidden. */
    private boolean known() {
        try {
            return (context.getPackageManager().getApplicationInfo(TARGET, PackageManager.MATCH_UNINSTALLED_PACKAGES).flags
                    & ApplicationInfo.FLAG_INSTALLED) != 0;
        } catch (PackageManager.NameNotFoundException e) {
            return false;
        }
    }

    private boolean installed(String packageName) {
        try {
            context.getPackageManager().getApplicationInfo(packageName, 0);
            return true;
        } catch (PackageManager.NameNotFoundException e) {
            return false;
        }
    }

    private void service() {
        check("binder", Shizuku.pingBinder(), "version " + Shizuku.getVersion());
        check("access", Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED, "uid " + Shizuku.getUid());
        if (Tsuyu.isAvailable()) managerCalls();
    }

    /** With access an app must not give itself more of it, read what others do, or end the service. */
    private void managerCalls() {
        ArrayList<Integer> open = new ArrayList<>();
        // These answer without an error. Let through, the last two would take the access of this app.
        int uid = Process.myUid(), mask = 2 | 4 /* allowed, denied */;
        if (Shizuku.getFlagsForUid(uid, mask) != 0) open.add(105);
        Shizuku.updateFlagsForUid(uid, mask, 4);
        Shizuku.dispatchPermissionConfirmationResult(uid, Process.myPid(), 0, new Bundle());
        for (int code : MANAGER_CALLS) if (!refused(code)) open.add(code);
        check("calls of the manager refused", open.isEmpty(), open);
        check("access after that", Shizuku.checkRemotePermission("android.permission.DUMP") == PackageManager.PERMISSION_GRANTED, uid);
    }

    /** Also if the service does not know the call. */
    private static boolean refused(int code) {
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            data.writeInterfaceToken("moe.shizuku.server.IShizukuService");
            if (!Shizuku.getBinder().transact(code, data, reply, 0)) return true;
            reply.readException();
        } catch (SecurityException e) {
            return true;
        } catch (RuntimeException | RemoteException e) {
            Log.w("TsuyuCheck", "call " + code, e);
        } finally {
            reply.recycle();
            data.recycle();
        }
        return false;
    }

    /** Some manufacturers take this right away from adb. Then the service cannot give access to apps as usual. */
    private void rights() {
        int granted = Shizuku.checkRemotePermission("android.permission.GRANT_RUNTIME_PERMISSIONS");
        check("GRANT_RUNTIME_PERMISSIONS", granted == PackageManager.PERMISSION_GRANTED, granted);
    }

    private void commands() throws Exception {
        IBinder service = bind(plain);
        String id = CheckUserService.run(service, "id -u");
        check("id -u", String.valueOf(Shizuku.getUid()).equals(id), id);
        String path = CheckUserService.run(service, "pm path " + context.getPackageName());
        check("pm path", path.startsWith("package:"), path);
    }

    /** The library hides it by now, but apps in use still start commands this way. */
    private static java.lang.Process newProcess(String... command) throws ReflectiveOperationException {
        Method start = Shizuku.class.getDeclaredMethod("newProcess", String[].class, String[].class, String.class);
        start.setAccessible(true);
        return (java.lang.Process) start.invoke(null, command, null, null);
    }

    /** Every command that an app waits for holds a call to the server. That must leave room for the calls of others. */
    private void waitingCommands() throws Exception {
        // More than the server has threads.
        for (int i = 0; i < 70; i++) {
            new Thread(() -> quietly(() -> newProcess("sleep", "6").waitFor())).start();
        }
        Thread.sleep(2_000);
        CountDownLatch answered = new CountDownLatch(1);
        new Thread(() -> {
            if (Shizuku.pingBinder()) answered.countDown();
        }).start();
        check("answer while an app waits for 70 commands", answered.await(3, TimeUnit.SECONDS), "within 3 s");
        // The next calls of this app are refused as long as the commands take up its share.
        Thread.sleep(5_000);
    }

    private void extension() throws RemoteException {
        Bundle caps = Tsuyu.capabilities();
        // A phone may run another version of Tsuyu than the one this app was built with.
        check("capabilities", caps != null && (caps.getInt(CAPABILITY_API_VERSION) == API_VERSION || !all), caps);
        ops = caps != null ? caps.getStringArrayList(CAPABILITY_OPS) : new ArrayList<>();
        output.note("supported: " + ops.size() + " of 14 " + ops);
        check("startInfo", Tsuyu.startInfo() != null, Tsuyu.startInfo());
        if (caps != null) scopes(caps.getInt(CAPABILITY_SCOPES));
        // The user can name the services that an app may call.
        if (all) output.note("services that answer: " + (reaches("package") ? "package " : "") + (reaches("power") ? "power" : ""));
    }

    private static boolean reaches(String service) throws RemoteException {
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            new ShizukuBinderWrapper(SystemServiceHelper.getSystemService(service)).transact(IBinder.PING_TRANSACTION, data, reply, 0);
            reply.readException();
            return true;
        } catch (SecurityException e) {
            return false;
        } finally {
            reply.recycle();
            data.recycle();
        }
    }

    /** The user can take the permission for any of them away. All are about an app that is not there, so nothing changes. */
    private void scopes(int scopes) {
        String app = "com.example.missing";
        ArrayList<String> wrong = new ArrayList<>();
        follows(wrong, scopes, SCOPE_PACKAGES, "setAppEnabled", () -> Tsuyu.setAppEnabled(app, false, user, 0));
        follows(wrong, scopes, SCOPE_PACKAGES, "setPackagesSuspended", () -> Tsuyu.setPackagesSuspended(new String[]{app}, true, user, 0));
        follows(wrong, scopes, SCOPE_PACKAGES, "forceStop", () -> Tsuyu.forceStop(app, user, 0));
        follows(wrong, scopes, SCOPE_PACKAGES, "setAppHidden", () -> Tsuyu.setAppHidden(app, true, user, 0));
        follows(wrong, scopes, SCOPE_PACKAGES, "setComponentEnabled",
                () -> Tsuyu.setComponentEnabled(app, app + ".Nothing", PackageManager.COMPONENT_ENABLED_STATE_DISABLED, user, 0));
        follows(wrong, scopes, SCOPE_INSTALL, "installPackage", () -> Tsuyu.installPackage(app, new ParcelFileDescriptor[0], user, 0));
        follows(wrong, scopes, SCOPE_INSTALL, "uninstallPackage", () -> Tsuyu.uninstallPackage(app, user, 0));
        follows(wrong, scopes, SCOPE_INSTALL, "installExistingPackage", () -> Tsuyu.installExistingPackage(app, user, 0));
        follows(wrong, scopes, SCOPE_APP_DATA, "clearAppData", () -> Tsuyu.clearAppData(app, user, 0));
        follows(wrong, scopes, SCOPE_APP_DATA, "clearAppCache", () -> Tsuyu.clearAppCache(app, user, 0));
        follows(wrong, scopes, SCOPE_APP_OPS, "setAppOpMode",
                () -> Tsuyu.setAppOpMode("android:run_any_in_background", app, user, AppOpsManager.MODE_ALLOWED, 0));
        follows(wrong, scopes, SCOPE_PERMISSIONS, "grantRuntimePermission", () -> Tsuyu.grantRuntimePermission(app, "android.permission.CAMERA", user, 0));
        follows(wrong, scopes, SCOPE_PERMISSIONS, "revokeRuntimePermission", () -> Tsuyu.revokeRuntimePermission(app, "android.permission.CAMERA", user, 0));
        follows(wrong, scopes, SCOPE_SETTINGS, "putSetting", () -> Tsuyu.putSetting("none", ANIMATION, "1", user, 0));
        check("operations follow the permissions", wrong.isEmpty(), wrong.isEmpty() ? Integer.toBinaryString(scopes) : wrong);
    }

    /** Notes the operation if the service does it without its permission, or refuses it with that. */
    private static void follows(ArrayList<String> wrong, int scopes, int scope, String op, IntSupplier call) {
        boolean allowed = (scopes & scope) != 0;
        try {
            // An older service may know neither the operation nor its permission.
            if (call.getAsInt() != RESULT_UNSUPPORTED && !allowed) wrong.add(op);
        } catch (SecurityException e) {
            if (allowed) wrong.add(op);
        }
    }

    private void install() throws Exception {
        check("target APK present", apk.isFile(), apk);
        result("installPackage dry run", TsuyuConstants.RESULT_OK, Tsuyu.installPackage(TARGET, files(apk), user, FLAG_DRY_RUN));
        check("dry run installed nothing", !installed(), installed());
        result("installPackage of another package", RESULT_INVALID, Tsuyu.installPackage("com.example.other", files(apk), user, 0));
        if (all) result("installPackage over Tsuyu", RESULT_INVALID, Tsuyu.installPackage(MANAGER, files(apk), user, 0));
        result("installPackage without files", RESULT_INVALID, Tsuyu.installPackage(TARGET, new ParcelFileDescriptor[0], user, 0));
        ParcelFileDescriptor[] pipe = ParcelFileDescriptor.createPipe();
        result("installPackage from a pipe", RESULT_INVALID, Tsuyu.installPackage(TARGET, new ParcelFileDescriptor[]{pipe[0]}, user, 0));
        pipe[1].close();
        result("installPackage", TsuyuConstants.RESULT_OK, Tsuyu.installPackage(TARGET, files(apk), user, 0));
        check("target installed", installed(), installed());
        result("installPackage again as update", TsuyuConstants.RESULT_OK, Tsuyu.installPackage(TARGET, files(apk), user, 0));
        String installer = installed() ? context.getPackageManager().getInstallerPackageName(TARGET) : null;
        check("checker is installer of record", context.getPackageName().equals(installer), installer);
    }

    private void components() {
        result("setComponentEnabled unknown class", RESULT_INVALID,
                Tsuyu.setComponentEnabled(TARGET, TARGET + ".Nothing", PackageManager.COMPONENT_ENABLED_STATE_DISABLED, user, 0));
        result("setComponentEnabled bad state", RESULT_INVALID, Tsuyu.setComponentEnabled(TARGET, TARGET_RECEIVER, 7, user, 0));
        result("setComponentEnabled off", TsuyuConstants.RESULT_OK,
                Tsuyu.setComponentEnabled(TARGET, TARGET_RECEIVER, PackageManager.COMPONENT_ENABLED_STATE_DISABLED, user, 0));
        if (ops.contains("setComponentEnabled")) {
            int state = context.getPackageManager().getComponentEnabledSetting(new ComponentName(TARGET, TARGET_RECEIVER));
            check("component is off", state == PackageManager.COMPONENT_ENABLED_STATE_DISABLED, state);
        }
        result("setComponentEnabled default", TsuyuConstants.RESULT_OK,
                Tsuyu.setComponentEnabled(TARGET, TARGET_RECEIVER, PackageManager.COMPONENT_ENABLED_STATE_DEFAULT, user, 0));
    }

    private void states() {
        result("setAppEnabled off", TsuyuConstants.RESULT_OK, Tsuyu.setAppEnabled(TARGET, false, user, 0));
        result("setAppEnabled on", TsuyuConstants.RESULT_OK, Tsuyu.setAppEnabled(TARGET, true, user, 0));
        result("setPackagesSuspended on", TsuyuConstants.RESULT_OK, Tsuyu.setPackagesSuspended(new String[]{TARGET}, true, user, 0));
        result("setPackagesSuspended off", TsuyuConstants.RESULT_OK, Tsuyu.setPackagesSuspended(new String[]{TARGET}, false, user, 0));
        result("forceStop", TsuyuConstants.RESULT_OK, Tsuyu.forceStop(TARGET, user, 0));
    }

    private void appOps() throws InterruptedException {
        CountDownLatch changed = new CountDownLatch(1);
        ITsuyuEventListener registration = listen(EVENT_APP_OPS, changed);
        try {
            check("addEventListener app ops", registration != null, registration);
            result("setAppOpMode", TsuyuConstants.RESULT_OK, Tsuyu.setAppOpMode("android:run_any_in_background", TARGET, user, AppOpsManager.MODE_IGNORED, 0));
            check("event for the app op", changed.await(10, TimeUnit.SECONDS), "within 10 s");
        } finally {
            if (registration != null) Tsuyu.removeEventListener(EVENT_APP_OPS, registration);
        }
        result("setAppOpMode back", TsuyuConstants.RESULT_OK, Tsuyu.setAppOpMode("android:run_any_in_background", TARGET, user, AppOpsManager.MODE_ALLOWED, 0));
    }

    /** Counts down once an event is about the target. */
    private ITsuyuEventListener listen(int stream, CountDownLatch latch) {
        return Tsuyu.addEventListener(stream, (s, event) -> {
            boolean aboutTarget = TARGET.equals(event.getString(EVENT_PACKAGE));
            // The names of other apps are nobody's business.
            if (all || aboutTarget) output.note("event " + event);
            if (aboutTarget) latch.countDown();
        });
    }

    @SuppressLint("ApplySharedPref")
    private void animation() {
        if (!all) left().edit().putString(ANIMATION, animationScale()).commit();
        result("putSetting", TsuyuConstants.RESULT_OK, Tsuyu.putSetting(SETTING_NAMESPACE_GLOBAL, ANIMATION, "1.0", user, 0));
    }

    private void permissions() {
        result("grantRuntimePermission", TsuyuConstants.RESULT_OK, Tsuyu.grantRuntimePermission(TARGET, "android.permission.CAMERA", user, 0));
        result("revokeRuntimePermission", TsuyuConstants.RESULT_OK, Tsuyu.revokeRuntimePermission(TARGET, "android.permission.CAMERA", user, 0));
        result("grantRuntimePermission of Tsuyu's own", RESULT_INVALID,
                Tsuyu.grantRuntimePermission(TARGET, "moe.shizuku.manager.permission.API_V23", user, 0));
    }

    private void hide() {
        result("setAppHidden on", TsuyuConstants.RESULT_OK, Tsuyu.setAppHidden(TARGET, true, user, 0));
        if (ops.contains("setAppHidden")) check("hidden app looks uninstalled", !installed(), installed());
        result("setAppHidden on again", TsuyuConstants.RESULT_OK, Tsuyu.setAppHidden(TARGET, true, user, 0));
        result("setAppHidden off", TsuyuConstants.RESULT_OK, Tsuyu.setAppHidden(TARGET, false, user, 0));
        check("app is back", installed(), installed());
    }

    private void cache() {
        result("clearAppCache", TsuyuConstants.RESULT_OK, Tsuyu.clearAppCache(TARGET, user, 0));
    }

    private void data() {
        result("clearAppData", TsuyuConstants.RESULT_OK, Tsuyu.clearAppData(TARGET, user, 0));
        if (all) result("clearAppData of Tsuyu", RESULT_INVALID, Tsuyu.clearAppData(MANAGER, user, 0));
        result("clearAppData of a missing app", RESULT_INVALID, Tsuyu.clearAppData("com.example.missing", user, 0));
    }

    /** With the events while the target goes. */
    private void uninstall() throws InterruptedException {
        CountDownLatch removed = new CountDownLatch(1);
        ITsuyuEventListener registration = listen(EVENT_PACKAGES, removed);
        Bundle caps = Tsuyu.capabilities();
        int[] streams = caps != null ? caps.getIntArray(TsuyuConstants.CAPABILITY_EVENTS) : null;
        boolean events = all && Build.VERSION.SDK_INT >= 35 || streams != null && Arrays.stream(streams).anyMatch(stream -> stream == EVENT_PACKAGES);
        try {
            event("addEventListener packages", events, registration != null, registration);
            if (all) result("uninstallPackage of Tsuyu", RESULT_INVALID, Tsuyu.uninstallPackage(MANAGER, user, 0));
            result("uninstallPackage dry run", TsuyuConstants.RESULT_OK, Tsuyu.uninstallPackage(TARGET, user, FLAG_DRY_RUN));
            check("dry run removed nothing", installed(), installed());
            result("uninstallPackage", TsuyuConstants.RESULT_OK, Tsuyu.uninstallPackage(TARGET, user, 0));
            check("target removed", !installed(TARGET), installed(TARGET));
            // Android does not tell the service, on no version seen so far.
            event("event for the removal", all, all && removed.await(10, TimeUnit.SECONDS), "within 10 s");
        } finally {
            if (registration != null) Tsuyu.removeEventListener(EVENT_PACKAGES, registration);
        }
    }

    /** A check of the events, in the middle of a group about something else. */
    private void event(String name, boolean offered, boolean ok, Object detail) {
        Group before = group;
        group = Group.EVENTS;
        check(name, !offered ? Status.NOT_OFFERED : ok ? Status.PASSED : Status.FAILED, detail);
        group = before;
    }

    /** A preinstalled app, as a debloater removes it for the user and brings it back. */
    private void systemApp() {
        check("system app present", installed(SYSTEM_APP), SYSTEM_APP);
        result("uninstallPackage keeping data", TsuyuConstants.RESULT_OK, Tsuyu.uninstallPackage(SYSTEM_APP, user, FLAG_KEEP_DATA));
        check("system app gone for the user", !installed(SYSTEM_APP), installed(SYSTEM_APP));
        result("installExistingPackage", TsuyuConstants.RESULT_OK, Tsuyu.installExistingPackage(SYSTEM_APP, user, 0));
        check("system app back", installed(SYSTEM_APP), installed(SYSTEM_APP));
        result("installExistingPackage of a missing app", RESULT_INVALID, Tsuyu.installExistingPackage("com.example.missing", user, 0));
    }

    /** Another user is out of reach. */
    private void otherUser() {
        try {
            Tsuyu.forceStop(TARGET, user + 1, 0);
            check("other user refused", false, "no exception");
        } catch (SecurityException e) {
            check("other user refused", true, e.getMessage());
        }
    }

    /** An unbind without removal ends none of them. */
    private void userServices() throws InterruptedException {
        try {
            IBinder first = bind(plain);
            int firstPid = CheckUserService.pid(first);
            check("user service bound", firstPid > 0, "process " + firstPid);
            Shizuku.unbindUserService(plain, connection, false);
            check("user service outlives its unbind", first != null && !ends(first, 2), "after 2 s");
            IBinder second = bind(plain);
            int secondPid = CheckUserService.pid(second);
            check("user service bound again is the same", firstPid > 0 && secondPid == firstPid, "process " + secondPid);
            Shizuku.unbindUserService(plain, connection, true);
            check("removed user service ends", ends(second, 5), "process " + firstPid);
            int thirdPid = CheckUserService.pid(bind(plain));
            // In one go, as an activity that turns does it: nobody has heard of the end of the first one yet.
            bound.clear();
            new Handler(Looper.getMainLooper()).post(() -> quietly(() -> {
                Shizuku.unbindUserService(plain, connection, true);
                Shizuku.bindUserService(plain, connection);
            }));
            int fourthPid = CheckUserService.pid(bound.poll(30, TimeUnit.SECONDS));
            check("user service bound right after its removal", fourthPid > 0 && fourthPid != thirdPid, "process " + fourthPid);
            Shizuku.unbindUserService(plain, connection, true);
            IBinder kept = bind(daemon);
            int keptPid = CheckUserService.pid(kept);
            check("daemon user service bound", keptPid > 0, "process " + keptPid);
            Shizuku.unbindUserService(daemon, connection, false);
            check("daemon user service outlives its unbind", kept != null && !ends(kept, 2), "after 2 s");
        } finally {
            Shizuku.unbindUserService(daemon, connection, true);
        }
    }

    /** Two places of an app use the same service. One of them ends its connection, and the other still hears of the end. */
    private void sharedUserService() throws InterruptedException {
        LinkedBlockingQueue<String> events = new LinkedBlockingQueue<>();
        class Place implements ServiceConnection {
            final String place;
            volatile IBinder service;

            Place(String place) {
                this.place = place;
            }

            @Override
            public void onServiceConnected(ComponentName name, IBinder binder) {
                service = binder;
                events.add(place + " connected");
            }

            @Override
            public void onServiceDisconnected(ComponentName name) {
                events.add(place + " disconnected");
            }
        }
        Place first = new Place("first");
        Place second = new Place("second");
        Shizuku.bindUserService(plain, first);
        check("first place connected", "first connected".equals(events.poll(30, TimeUnit.SECONDS)), "");
        Shizuku.bindUserService(plain, second);
        long end = System.currentTimeMillis() + 10_000;
        while (second.service == null && System.currentTimeMillis() < end) Thread.sleep(100);
        check("second place connected", second.service != null, "");
        Shizuku.unbindUserService(plain, first, false);
        // As an app does that ends it in onStop and in onDestroy.
        Shizuku.unbindUserService(plain, first, false);
        events.clear();
        quietly(() -> CheckUserService.run(second.service, "kill -9 $PPID"));
        String event = events.poll(12, TimeUnit.SECONDS);
        check("only the other place hears of the end", "second disconnected".equals(event) && events.poll(1, TimeUnit.SECONDS) == null, event);
        quietly(() -> Shizuku.unbindUserService(plain, second, true));
    }

    /** An app that keeps its user service running binds it again once it hears of the end. The server may not know yet. */
    private void endedUserService() throws InterruptedException {
        LinkedBlockingQueue<IBinder> found = new LinkedBlockingQueue<>();
        ServiceConnection keeper = new ServiceConnection() {
            @Override
            public void onServiceConnected(ComponentName name, IBinder service) {
                found.add(service);
            }

            @Override
            public void onServiceDisconnected(ComponentName name) {
                Shizuku.bindUserService(plain, this);
            }
        };
        Shizuku.bindUserService(plain, keeper);
        IBinder first = found.poll(30, TimeUnit.SECONDS);
        quietly(() -> CheckUserService.run(first, "kill -9 $PPID"));
        IBinder again = found.poll(12, TimeUnit.SECONDS);
        // It may still be the binder of the process that ended.
        while (again != null && !again.pingBinder()) again = found.poll(12, TimeUnit.SECONDS);
        check("user service bound again after its end", again != null, "process " + CheckUserService.pid(again));
        // Else it would come back once more.
        Shizuku.unbindUserService(plain, keeper, false);
        Shizuku.unbindUserService(plain, keeper, true);
    }

    /**
     * The other processes of an app hear of the service through a broadcast, which any app can send before Android 13. It
     * may only say that there is a service. This process stands in for another one.
     */
    private void forgedService() throws InterruptedException {
        IBinder real = Shizuku.getBinder();
        ShizukuProvider.setIsProviderProcess(false);
        ShizukuProvider.requestBinderForNonProviderProcess(context.getApplicationContext());
        context.sendBroadcast(new Intent(ShizukuProvider.ACTION_BINDER_RECEIVED).setPackage(context.getPackageName())
                .putExtra("moe.shizuku.privileged.api.intent.extra.BINDER", new BinderContainer(new Binder())));
        Thread.sleep(2_000);
        ShizukuProvider.setIsProviderProcess(true);
        IBinder taken = Shizuku.getBinder();
        // The other checks need the real one.
        Shizuku.onBinderReceived(real, context.getPackageName());
        check("forged service is not taken", taken == real, taken);
    }

    /** The name goes into a command of the server, where it has to stay one word whatever the app puts into it. */
    private void namedUserService() throws Exception {
        String name = "it's $(id) & more";
        Shizuku.UserServiceArgs args = userService("named", false).processNameSuffix(name);
        IBinder service = bind(args);
        String found = service == null ? "no service" : CheckUserService.run(service, "cat /proc/$PPID/cmdline");
        check("user service keeps its name", found.equals(context.getPackageName() + ":" + name), found);
        Shizuku.unbindUserService(args, connection, true);
    }

    /** One that cannot start is reported, once the server gives up on it. */
    private void brokenUserService() throws InterruptedException {
        bound.clear();
        CountDownLatch gone = new CountDownLatch(1);
        Shizuku.UserServiceArgs broken = new Shizuku.UserServiceArgs(new ComponentName(context, BrokenUserService.class))
                .processNameSuffix("broken").daemon(false);
        // Given up by the client before its time is over, a start is no failure and does not use up the reports.
        for (int i = 0; i < 3; i++) {
            Shizuku.bindUserService(broken, connection);
            Shizuku.unbindUserService(broken, connection, true);
        }
        Shizuku.bindUserService(broken, new ServiceConnection() {
            @Override
            public void onServiceConnected(ComponentName name, IBinder service) {
            }

            @Override
            public void onServiceDisconnected(ComponentName name) {
                gone.countDown();
            }
        });
        check("user service that fails is reported", gone.await(20, TimeUnit.SECONDS), "within 20 s");
    }

    private Shizuku.UserServiceArgs userService(String tag, boolean daemon) {
        return new Shizuku.UserServiceArgs(new ComponentName(context, CheckUserService.class))
                .tag(tag).processNameSuffix(tag).daemon(daemon);
    }

    /** The binder of the user service, or null if it does not come. */
    private IBinder bind(Shizuku.UserServiceArgs args) throws InterruptedException {
        bound.clear();
        Shizuku.bindUserService(args, connection);
        return bound.poll(30, TimeUnit.SECONDS);
    }

    private static boolean ends(IBinder service, int seconds) throws InterruptedException {
        for (int i = 0; i < seconds * 10 && service != null && service.pingBinder(); i++) Thread.sleep(100);
        return service == null || !service.pingBinder();
    }

    private static ParcelFileDescriptor[] files(File apk) throws Exception {
        return new ParcelFileDescriptor[]{ParcelFileDescriptor.open(apk, ParcelFileDescriptor.MODE_READ_ONLY)};
    }
}
