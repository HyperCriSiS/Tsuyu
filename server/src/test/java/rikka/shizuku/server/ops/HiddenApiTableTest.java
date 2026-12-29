package rikka.shizuku.server.ops;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.regex.Pattern;

/**
 * Every hidden Android API the server reaches by name, in one place.
 *
 * <p>The {@link HiddenMethod} constants of {@link #SHIMS} are read from the shims themselves. The
 * names other classes look up by reflection are listed in {@link #OTHER}; keep that table in step
 * when such a lookup is added, renamed or removed.
 *
 * <p>The test checks the format of every entry and, where the class is on the test classpath
 * (android.jar of compileSdk and the hidden-api stubs), that the method exists there with one of
 * the listed signatures. Classes missing from both are reported as unchecked, not as a failure.
 *
 * <p>For each new Android version: raise compileSdk and the hidden-api stub version, run
 * {@code ./gradlew :server:testDebugUnitTest}, then for each failure compare the method in the AOSP
 * source of the new version. If the parameters changed, add the new signature first in the list
 * (and its arguments in the shim); if the method was removed, report the operation as unsupported.
 * Finally check the names on a device of that version, since the stubs lag behind the platform.
 */
public class HiddenApiTableTest {

    private static final Class<?>[] SHIMS = {AppOpsShim.class, InstallShim.class, PackageShim.class, ProcessShim.class};

    /** Class name, method name and the simple names of its parameter types, separated by commas. */
    static final String[][] OTHER = {
            // Android17Compat (a trailing "*" matches any further parameters)
            {"android.content.pm.IPackageManager$Stub", "asInterface", "IBinder"},
            {"android.permission.IPermissionManager$Stub", "asInterface", "IBinder"},
            {"android.content.pm.IPackageManager", "getPackageInfo", "String,long*"},
            {"android.content.pm.IPackageManager", "getApplicationInfo", "String,long*"},
            {"android.permission.IPermissionManager", "checkPermission", "String,String*"},
            {"android.permission.IPermissionManager", "checkPermission", "String,int*"},
            {"android.permission.IPermissionManager", "grantRuntimePermission", "String,String*"},
            {"android.permission.IPermissionManager", "revokeRuntimePermission", "String,String*"},
            // InstalledPackagesCompat
            {"android.content.pm.PackageManager", "getInstalledPackagesAsUser", "int,int"},
            {"android.content.pm.IPackageManager", "getInstalledPackages", "long,int", "int,int"},
            // RunningPackages
            {"android.app.IActivityManager$Stub", "asInterface", "IBinder"},
            {"android.app.IActivityManager", "getRunningAppProcesses", ""},
            {"android.app.ActivityThread", "currentActivityThread", ""},
            {"android.app.ActivityThread", "systemMain", ""},
            {"android.app.ActivityThread", "getSystemContext", ""},
            // AppOpsShim
            {"android.app.AppOpsManager", "strOpToOp", "String"},
            {"android.app.AppOpsManager", "strDebugOpToOp", "String"},
            {"android.app.AppOpsManager", "opToName", "int"},
    };

    /**
     * Entries that android.jar and the hidden-api stubs do not have with any listed signature,
     * because the stubs predate them or the method is hidden from android.jar. The test fails when
     * this list and the result differ in either direction, so a new compileSdk or stub version shows
     * both what disappeared and what can be checked now.
     */
    static final List<String> NOT_IN_STUBS = Arrays.asList(
            "android.app.AppOpsManager.opToName",
            "android.app.AppOpsManager.strDebugOpToOp",
            "android.app.AppOpsManager.strOpToOp",
            "android.app.IActivityManager.clearApplicationUserData",
            "android.app.IActivityManager.getRunningAppProcesses",
            "android.app.IActivityManager.killUid",
            "android.content.pm.IPackageInstaller.createSession",
            "android.content.pm.IPackageInstaller.uninstall",
            "android.content.pm.IPackageManager.checkPackageStartable",
            "android.content.pm.IPackageManager.deleteApplicationCacheFilesAsUser",
            "android.content.pm.IPackageManager.getActivityInfo",
            "android.content.pm.IPackageManager.getProviderInfo",
            "android.content.pm.IPackageManager.getReceiverInfo",
            "android.content.pm.IPackageManager.getServiceInfo",
            "android.content.pm.IPackageManager.registerPackageMonitorCallback",
            "android.content.pm.IPackageManager.setApplicationEnabledSetting",
            "android.content.pm.IPackageManager.setApplicationHiddenSettingAsUser",
            "android.content.pm.IPackageManager.setComponentEnabledSetting",
            "android.content.pm.IPackageManager.setPackagesSuspendedAsUser",
            "android.content.pm.IPackageManager.unregisterPackageMonitorCallback",
            "android.content.pm.PackageManager.getInstalledPackagesAsUser",
            "android.permission.IPermissionManager.checkPermission String,int*",
            "com.android.internal.app.IAppOpsService.startWatchingMode",
            "com.android.internal.app.IAppOpsService.stopWatchingMode");

    private static final Pattern CLASS = Pattern.compile("[a-z]+(\\.[a-z0-9_]+)+\\.[A-Z][A-Za-z0-9_]*(\\$[A-Z][A-Za-z0-9_]*)?");
    private static final Pattern NAME = Pattern.compile("[a-z][A-Za-z0-9]*");
    private static final Pattern SIGNATURE = Pattern.compile("|[A-Za-z][A-Za-z0-9]*(\\[])?(,[A-Za-z][A-Za-z0-9]*(\\[])?)*\\*?");

    /** Class name, method name and signatures of every entry. */
    static List<String[]> table() throws Exception {
        List<String[]> entries = new ArrayList<>();
        for (Class<?> shim : SHIMS) {
            for (Field field : shim.getDeclaredFields()) {
                if (Modifier.isStatic(field.getModifiers()) && field.getType() == HiddenMethod.class) {
                    field.setAccessible(true);
                    HiddenMethod method = (HiddenMethod) field.get(null);
                    List<String> entry = new ArrayList<>();
                    entry.add((String) read(method, "type"));
                    entry.add((String) read(method, "name"));
                    entry.addAll(Arrays.asList((String[]) read(method, "signatures")));
                    entries.add(entry.toArray(new String[0]));
                }
            }
        }
        entries.addAll(Arrays.asList(OTHER));
        return entries;
    }

    private static Object read(HiddenMethod method, String name) throws Exception {
        Field field = HiddenMethod.class.getDeclaredField(name);
        field.setAccessible(true);
        return field.get(method);
    }

    @Test
    public void everyEntryIsWellFormed() throws Exception {
        List<String[]> table = table();
        assertTrue(table.size() > OTHER.length);
        for (String[] entry : table) {
            String id = String.join(" ", entry);
            assertTrue("at least one signature: " + id, entry.length >= 3);
            assertTrue("class name: " + id, CLASS.matcher(entry[0]).matches());
            assertTrue("method name: " + id, NAME.matcher(entry[1]).matches());
            for (int i = 2; i < entry.length; i++) {
                assertTrue("signature: " + id, SIGNATURE.matcher(entry[i]).matches());
            }
            assertEquals("no duplicate signatures: " + id, entry.length - 2,
                    Arrays.stream(entry, 2, entry.length).distinct().count());
        }
    }

    @Test
    public void everyEntryExistsInTheStubs() throws Exception {
        List<String> missing = new ArrayList<>();
        List<String> unchecked = new ArrayList<>();
        for (String[] entry : table()) {
            Class<?> type;
            try {
                type = Class.forName(entry[0], false, getClass().getClassLoader());
            } catch (ClassNotFoundException e) {
                unchecked.add(entry[0]);
                continue;
            }
            String[] signatures = Arrays.copyOfRange(entry, 2, entry.length);
            if (select(type, entry[1], signatures) < 0) {
                String id = entry[0] + "." + entry[1];
                missing.add(NOT_IN_STUBS.contains(id) ? id : id + " " + String.join(" ", signatures));
            }
        }
        if (!unchecked.isEmpty()) {
            System.out.println("Not on the test classpath, unchecked: " + unchecked);
        }
        missing.sort(null);
        assertEquals("Entries not found with any listed signature (update NOT_IN_STUBS only after checking AOSP)",
                NOT_IN_STUBS, missing);
    }

    /** As {@link HiddenMethod#select}, but over declared methods and with prefix signatures. */
    private static int select(Class<?> type, String name, String... signatures) {
        for (int i = 0; i < signatures.length; i++) {
            for (Method method : type.getDeclaredMethods()) {
                if (!method.getName().equals(name)) {
                    continue;
                }
                StringBuilder sb = new StringBuilder();
                for (Class<?> parameter : method.getParameterTypes()) {
                    sb.append(sb.length() == 0 ? "" : ",").append(parameter.getSimpleName());
                }
                String signature = signatures[i];
                if (signature.endsWith("*") ? sb.toString().startsWith(signature.substring(0, signature.length() - 1))
                        : signature.contentEquals(sb)) {
                    return i;
                }
            }
        }
        return -1;
    }
}
