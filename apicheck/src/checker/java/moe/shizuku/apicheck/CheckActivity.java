package moe.shizuku.apicheck;

import static rikka.shizuku.TsuyuConstants.*;

import android.app.Activity;
import android.app.AppOpsManager;
import android.content.ComponentName;
import android.content.ServiceConnection;
import android.content.pm.PackageManager;
import android.os.Bundle;
import android.os.IBinder;
import android.os.Parcel;
import android.os.ParcelFileDescriptor;
import android.os.Process;
import android.util.Log;
import android.widget.ScrollView;
import android.widget.TextView;

import java.io.File;
import java.util.ArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import moe.shizuku.server.ITsuyuEventListener;
import rikka.shizuku.Shizuku;
import rikka.shizuku.Tsuyu;
import rikka.shizuku.TsuyuConstants;

/**
 * Calls every operation of the Tsuyu API against the target app and logs one line per check with the
 * tag "TsuyuApiCheck". Needs the Shizuku permission from Tsuyu and the APK of the target flavor at
 * files/target.apk. Started with "am start -n moe.shizuku.apicheck/.CheckActivity".
 */
public class CheckActivity extends Activity {

    private static final String TAG = "TsuyuApiCheck";
    private static final String TARGET = "moe.shizuku.apicheck.target";
    private static final String TARGET_RECEIVER = "moe.shizuku.apicheck.TargetReceiver";
    private static final String MANAGER = "moe.shizuku.privileged.api";
    /** A harmless app that ships with Android. */
    private static final String SYSTEM_APP = "com.android.egg";

    private TextView text;
    private ArrayList<String> ops = new ArrayList<>();
    private int passed;
    private int failed;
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

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        text = new TextView(this);
        text.setTextIsSelectable(true);
        ScrollView scroll = new ScrollView(this);
        scroll.addView(text);
        setContentView(scroll);
        if (!Shizuku.pingBinder()) {
            log("Tsuyu is not running");
        } else if (Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED) {
            log("Asking Tsuyu for access. Allow it, then start this app again.");
            Shizuku.requestPermission(1);
        } else {
            new Thread(this::runAll).start();
        }
    }

    private void log(String line) {
        Log.i(TAG, line);
        runOnUiThread(() -> text.append(line + "\n"));
    }

    private void check(String name, boolean ok, Object detail) {
        if (ok) passed++; else failed++;
        log((ok ? "PASS " : "FAIL ") + name + " -> " + detail);
    }

    /** For an operation the device does not support, every call has to answer RESULT_UNSUPPORTED instead. */
    private void result(String name, int expected, int actual) {
        String op = name.split(" ")[0];
        if (!ops.isEmpty() && !ops.contains(op) && expected != RESULT_INVALID) expected = RESULT_UNSUPPORTED;
        check(name, actual == expected, "result " + actual);
    }

    private boolean installed() {
        return installed(TARGET);
    }

    private boolean installed(String packageName) {
        try {
            getPackageManager().getApplicationInfo(packageName, 0);
            return true;
        } catch (PackageManager.NameNotFoundException e) {
            return false;
        }
    }

    private void runAll() {
        int user = Process.myUid() / 100000;
        try {
            Bundle caps = Tsuyu.capabilities();
            check("capabilities", caps != null && caps.getInt(CAPABILITY_API_VERSION) == API_VERSION, caps);
            ops = caps != null ? caps.getStringArrayList(CAPABILITY_OPS) : new ArrayList<>();
            log("supported: " + ops.size() + " of 14 " + ops);
            check("startInfo", Tsuyu.startInfo() != null, Tsuyu.startInfo());

            // Installing
            File apk = new File(getFilesDir(), "target.apk");
            check("target APK present", apk.isFile(), apk);
            result("installPackage dry run", TsuyuConstants.RESULT_OK, Tsuyu.installPackage(TARGET, files(apk), user, FLAG_DRY_RUN));
            check("dry run installed nothing", !installed(), installed());
            result("installPackage of another package", RESULT_INVALID, Tsuyu.installPackage("com.example.other", files(apk), user, 0));
            result("installPackage over Tsuyu", RESULT_INVALID, Tsuyu.installPackage(MANAGER, files(apk), user, 0));
            result("installPackage without files", RESULT_INVALID, Tsuyu.installPackage(TARGET, new ParcelFileDescriptor[0], user, 0));
            ParcelFileDescriptor[] pipe = ParcelFileDescriptor.createPipe();
            result("installPackage from a pipe", RESULT_INVALID, Tsuyu.installPackage(TARGET, new ParcelFileDescriptor[]{pipe[0]}, user, 0));
            pipe[1].close();
            result("installPackage", TsuyuConstants.RESULT_OK, Tsuyu.installPackage(TARGET, files(apk), user, 0));
            check("target installed", installed(), installed());
            result("installPackage again as update", TsuyuConstants.RESULT_OK, Tsuyu.installPackage(TARGET, files(apk), user, 0));
            String installer = installed() ? getPackageManager().getInstallerPackageName(TARGET) : null;
            check("checker is installer of record", getPackageName().equals(installer), installer);

            // Components
            result("setComponentEnabled unknown class", RESULT_INVALID,
                    Tsuyu.setComponentEnabled(TARGET, TARGET + ".Nothing", PackageManager.COMPONENT_ENABLED_STATE_DISABLED, user, 0));
            result("setComponentEnabled bad state", RESULT_INVALID, Tsuyu.setComponentEnabled(TARGET, TARGET_RECEIVER, 7, user, 0));
            result("setComponentEnabled off", TsuyuConstants.RESULT_OK,
                    Tsuyu.setComponentEnabled(TARGET, TARGET_RECEIVER, PackageManager.COMPONENT_ENABLED_STATE_DISABLED, user, 0));
            if (ops.contains("setComponentEnabled")) {
                int state = getPackageManager().getComponentEnabledSetting(new android.content.ComponentName(TARGET, TARGET_RECEIVER));
                check("component is off", state == PackageManager.COMPONENT_ENABLED_STATE_DISABLED, state);
            }
            result("setComponentEnabled default", TsuyuConstants.RESULT_OK,
                    Tsuyu.setComponentEnabled(TARGET, TARGET_RECEIVER, PackageManager.COMPONENT_ENABLED_STATE_DEFAULT, user, 0));

            // The operations from API 1
            result("setAppEnabled off", TsuyuConstants.RESULT_OK, Tsuyu.setAppEnabled(TARGET, false, user, 0));
            result("setAppEnabled on", TsuyuConstants.RESULT_OK, Tsuyu.setAppEnabled(TARGET, true, user, 0));
            result("setPackagesSuspended on", TsuyuConstants.RESULT_OK, Tsuyu.setPackagesSuspended(new String[]{TARGET}, true, user, 0));
            result("setPackagesSuspended off", TsuyuConstants.RESULT_OK, Tsuyu.setPackagesSuspended(new String[]{TARGET}, false, user, 0));
            result("forceStop", TsuyuConstants.RESULT_OK, Tsuyu.forceStop(TARGET, user, 0));
            CountDownLatch opChanged = new CountDownLatch(1);
            ITsuyuEventListener opRegistration = Tsuyu.addEventListener(EVENT_APP_OPS, (stream, event) -> {
                log("event " + event);
                if (TARGET.equals(event.getString(EVENT_PACKAGE))) opChanged.countDown();
            });
            check("addEventListener app ops", opRegistration != null, opRegistration);
            result("setAppOpMode", TsuyuConstants.RESULT_OK, Tsuyu.setAppOpMode("android:run_any_in_background", TARGET, user, AppOpsManager.MODE_IGNORED, 0));
            check("event for the app op", opChanged.await(10, TimeUnit.SECONDS), "within 10 s");
            if (opRegistration != null) Tsuyu.removeEventListener(EVENT_APP_OPS, opRegistration);
            result("setAppOpMode back", TsuyuConstants.RESULT_OK, Tsuyu.setAppOpMode("android:run_any_in_background", TARGET, user, AppOpsManager.MODE_ALLOWED, 0));
            result("putSetting", TsuyuConstants.RESULT_OK, Tsuyu.putSetting(SETTING_NAMESPACE_GLOBAL, "animator_duration_scale", "1.0", user, 0));
            result("grantRuntimePermission", TsuyuConstants.RESULT_OK, Tsuyu.grantRuntimePermission(TARGET, "android.permission.CAMERA", user, 0));
            result("revokeRuntimePermission", TsuyuConstants.RESULT_OK, Tsuyu.revokeRuntimePermission(TARGET, "android.permission.CAMERA", user, 0));
            result("grantRuntimePermission of Tsuyu's own", RESULT_INVALID,
                    Tsuyu.grantRuntimePermission(TARGET, "moe.shizuku.manager.permission.API_V23", user, 0));

            // Hiding
            result("setAppHidden on", TsuyuConstants.RESULT_OK, Tsuyu.setAppHidden(TARGET, true, user, 0));
            if (ops.contains("setAppHidden")) check("hidden app looks uninstalled", !installed(), installed());
            result("setAppHidden on again", TsuyuConstants.RESULT_OK, Tsuyu.setAppHidden(TARGET, true, user, 0));
            result("setAppHidden off", TsuyuConstants.RESULT_OK, Tsuyu.setAppHidden(TARGET, false, user, 0));
            check("app is back", installed(), installed());

            // Data
            result("clearAppCache", TsuyuConstants.RESULT_OK, Tsuyu.clearAppCache(TARGET, user, 0));
            result("clearAppData", TsuyuConstants.RESULT_OK, Tsuyu.clearAppData(TARGET, user, 0));
            result("clearAppData of Tsuyu", RESULT_INVALID, Tsuyu.clearAppData(MANAGER, user, 0));
            result("clearAppData of a missing app", RESULT_INVALID, Tsuyu.clearAppData("com.example.missing", user, 0));

            // Events while the target goes and comes back
            CountDownLatch removed = new CountDownLatch(1);
            ITsuyuEventListener registration = Tsuyu.addEventListener(EVENT_PACKAGES, (stream, event) -> {
                log("event " + event);
                if (TARGET.equals(event.getString(EVENT_PACKAGE))) removed.countDown();
            });
            check("addEventListener packages", registration != null, registration);

            // Uninstalling
            result("uninstallPackage of Tsuyu", RESULT_INVALID, Tsuyu.uninstallPackage(MANAGER, user, 0));
            result("uninstallPackage dry run", TsuyuConstants.RESULT_OK, Tsuyu.uninstallPackage(TARGET, user, FLAG_DRY_RUN));
            check("dry run removed nothing", installed(), installed());
            result("uninstallPackage", TsuyuConstants.RESULT_OK, Tsuyu.uninstallPackage(TARGET, user, 0));
            check("target removed", !installed(TARGET), installed(TARGET));
            check("event for the removal", removed.await(10, TimeUnit.SECONDS), "within 10 s");
            if (registration != null) Tsuyu.removeEventListener(EVENT_PACKAGES, registration);

            // A preinstalled app, as a debloater removes it for the user and brings it back.
            check("system app present", installed(SYSTEM_APP), SYSTEM_APP);
            result("uninstallPackage keeping data", TsuyuConstants.RESULT_OK, Tsuyu.uninstallPackage(SYSTEM_APP, user, FLAG_KEEP_DATA));
            check("system app gone for the user", !installed(SYSTEM_APP), installed(SYSTEM_APP));
            result("installExistingPackage", TsuyuConstants.RESULT_OK, Tsuyu.installExistingPackage(SYSTEM_APP, user, 0));
            check("system app back", installed(SYSTEM_APP), installed(SYSTEM_APP));
            result("installExistingPackage of a missing app", RESULT_INVALID, Tsuyu.installExistingPackage("com.example.missing", user, 0));

            // Another user is out of reach.
            try {
                Tsuyu.forceStop(TARGET, user + 1, 0);
                check("other user refused", false, "no exception");
            } catch (SecurityException e) {
                check("other user refused", true, e.getMessage());
            }

            // User services: an unbind without removal ends none of them.
            Shizuku.UserServiceArgs plain = userService("plain", false);
            Shizuku.UserServiceArgs daemon = userService("daemon", true);
            try {
                IBinder first = bind(plain);
                int firstPid = pid(first);
                check("user service bound", firstPid > 0, "process " + firstPid);
                Shizuku.unbindUserService(plain, connection, false);
                check("user service outlives its unbind", first != null && !ends(first, 2), "after 2 s");
                IBinder second = bind(plain);
                check("user service bound again is the same", firstPid > 0 && pid(second) == firstPid, "process " + pid(second));
                Shizuku.unbindUserService(plain, connection, true);
                check("removed user service ends", ends(second, 5), "process " + firstPid);
                IBinder kept = bind(daemon);
                check("daemon user service bound", pid(kept) > 0, "process " + pid(kept));
                Shizuku.unbindUserService(daemon, connection, false);
                check("daemon user service outlives its unbind", kept != null && !ends(kept, 2), "after 2 s");
            } finally {
                Shizuku.unbindUserService(daemon, connection, true);
            }
            // One that cannot start is reported, once the server gives up on it.
            bound.clear();
            CountDownLatch gone = new CountDownLatch(1);
            Shizuku.UserServiceArgs broken = new Shizuku.UserServiceArgs(new ComponentName(this, BrokenUserService.class))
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
            check("user service that fails is reported", gone.await(40, TimeUnit.SECONDS), "within 40 s");
            // Left for the test on the emulator: this service has to end with the process of the checker.
            check("user service left unbound", pid(bind(plain)) > 0, plain);
            Shizuku.unbindUserService(plain, connection, false);
        } catch (Throwable tr) {
            check("no exception", false, Log.getStackTraceString(tr));
        }
        log("DONE passed=" + passed + " failed=" + failed);
    }

    private Shizuku.UserServiceArgs userService(String tag, boolean daemon) {
        return new Shizuku.UserServiceArgs(new ComponentName(this, CheckUserService.class))
                .tag(tag).processNameSuffix(tag).daemon(daemon);
    }

    /** The binder of the user service, or null if it does not come. */
    private IBinder bind(Shizuku.UserServiceArgs args) throws InterruptedException {
        bound.clear();
        Shizuku.bindUserService(args, connection);
        return bound.poll(30, TimeUnit.SECONDS);
    }

    private static int pid(IBinder service) {
        if (service == null) return -1;
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            service.transact(CheckUserService.TRANSACTION_PID, data, reply, 0);
            return reply.readInt();
        } catch (Exception e) {
            return -1;
        } finally {
            data.recycle();
            reply.recycle();
        }
    }

    private static boolean ends(IBinder service, int seconds) throws InterruptedException {
        for (int i = 0; i < seconds * 10 && service != null && service.pingBinder(); i++) Thread.sleep(100);
        return service == null || !service.pingBinder();
    }

    private static ParcelFileDescriptor[] files(File apk) throws Exception {
        return new ParcelFileDescriptor[]{ParcelFileDescriptor.open(apk, ParcelFileDescriptor.MODE_READ_ONLY)};
    }
}
