package rikka.shizuku.server.ops;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import android.content.pm.PermissionInfo;

import org.junit.Test;

public class ShimsTest {

    // Stand-ins with the simple names of the framework types.
    static class PersistableBundle {
    }

    static class SuspendDialogInfo {
    }

    interface Android7 {
        String[] setPackagesSuspendedAsUser(String[] packageNames, boolean suspended, int userId);
    }

    interface Android9 {
        String[] setPackagesSuspendedAsUser(String[] packageNames, boolean suspended, PersistableBundle appExtras,
                PersistableBundle launcherExtras, String dialogMessage, String callingPackage, int userId);
    }

    interface Android10 {
        String[] setPackagesSuspendedAsUser(String[] packageNames, boolean suspended, PersistableBundle appExtras,
                PersistableBundle launcherExtras, SuspendDialogInfo dialogInfo, String callingPackage, int userId);
    }

    interface Android14 {
        String[] setPackagesSuspendedAsUser(String[] packageNames, boolean suspended, PersistableBundle appExtras,
                PersistableBundle launcherExtras, SuspendDialogInfo dialogInfo, int flags, String callingPackage, int userId);
    }

    interface Android15 {
        String[] setPackagesSuspendedAsUser(String[] packageNames, boolean suspended, PersistableBundle appExtras,
                PersistableBundle launcherExtras, SuspendDialogInfo dialogInfo, int flags, String suspendingPackage,
                int suspendingUserId, int targetUserId);
    }

    interface Unknown {
        String[] setPackagesSuspendedAsUser(String[] packageNames, boolean suspended, long flags, int userId);

        void other(String[] packageNames, boolean suspended, int userId);
    }

    private static int variant(Class<?> type) {
        return HiddenMethod.select(type, "setPackagesSuspendedAsUser", PackageShim.SUSPEND_SIGNATURES);
    }

    @Test
    public void onlyAFrozenPackageIsBeingInstalled() {
        assertTrue(PackageShim.isFrozen(new SecurityException("Package com.example is currently frozen!")));
        assertFalse(PackageShim.isFrozen(new SecurityException("Package com.example was not found!")));
        assertFalse(PackageShim.isFrozen(new SecurityException("Package com.example.frozen is not encryption aware!")));
        assertFalse(PackageShim.isFrozen(new SecurityException()));
        assertFalse(PackageShim.isFrozen(new UnsupportedOperationException("is currently frozen")));
    }

    @Test
    public void everyKnownAndroidVersionGetsItsOwnSignature() {
        assertEquals(0, variant(Android15.class));
        assertEquals(1, variant(Android14.class));
        assertEquals(2, variant(Android10.class));
        assertEquals(3, variant(Android9.class));
        assertEquals(4, variant(Android7.class));
    }

    @Test
    public void unknownSignatureIsNotCalled() {
        assertEquals(-1, variant(Unknown.class));
        assertEquals(-1, variant(Object.class));
    }

    @Test
    public void argumentsFitTheSignature() throws Exception {
        String[] names = {"com.example.app"};
        Class<?>[] types = {Android15.class, Android14.class, Android10.class, Android9.class, Android7.class};
        for (int i = 0; i < types.length; i++) {
            Object[] args = PackageShim.suspendArgs(i, names, true, "com.android.shell", 10);
            Class<?>[] parameters = types[i].getMethods()[0].getParameterTypes();
            assertEquals(parameters.length, args.length);
            for (int j = 0; j < args.length; j++) {
                if (args[j] != null && !parameters[j].isPrimitive()) {
                    assertEquals(parameters[j], args[j].getClass());
                }
            }
            // The user the change is for always comes last.
            assertEquals(10, args[args.length - 1]);
            assertEquals(names, args[0]);
            assertEquals(true, args[1]);
        }
        assertEquals("com.android.shell", PackageShim.suspendArgs(0, names, true, "com.android.shell", 10)[6]);
        assertEquals(0, PackageShim.suspendArgs(0, names, true, "com.android.shell", 10)[7]);
        assertEquals("com.android.shell", PackageShim.suspendArgs(1, names, true, "com.android.shell", 10)[6]);
        assertEquals("com.android.shell", PackageShim.suspendArgs(2, names, true, "com.android.shell", 10)[5]);
    }

    @Test
    public void opNamesChooseTheirLookup() {
        assertEquals("strOpToOp", AppOpsShim.lookup("android:camera"));
        assertEquals("strDebugOpToOp", AppOpsShim.lookup("CAMERA"));
    }

    @Test
    public void onlyAnimationScalesInRangeAreWritten() {
        assertEquals("0.5", SettingsShim.accepted("global", "window_animation_scale", "0.5"));
        assertEquals("1.0", SettingsShim.accepted("global", "animator_duration_scale", "1"));
        assertEquals("10.0", SettingsShim.accepted("global", "transition_animation_scale", "10"));
        assertNull(SettingsShim.accepted("global", "adb_enabled", "1"));
        assertNull(SettingsShim.accepted("secure", "window_animation_scale", "1"));
        assertNull(SettingsShim.accepted("global", "window_animation_scale", "11"));
        assertNull(SettingsShim.accepted("global", "window_animation_scale", "-1"));
        assertNull(SettingsShim.accepted("global", "window_animation_scale", "NaN"));
        assertNull(SettingsShim.accepted("global", "window_animation_scale", "fast"));
        assertNull(SettingsShim.accepted("global", "window_animation_scale", null));
        assertNull(SettingsShim.accepted(null, null, "1"));
    }

    @Test
    public void onlyDangerousPermissionsCountAsRuntimePermissions() {
        assertTrue(PackageShim.isRuntime(PermissionInfo.PROTECTION_DANGEROUS));
        // The flags above the base level do not matter.
        assertTrue(PackageShim.isRuntime(PermissionInfo.PROTECTION_DANGEROUS | PermissionInfo.PROTECTION_FLAG_INSTANT));
        assertFalse(PackageShim.isRuntime(PermissionInfo.PROTECTION_NORMAL));
        assertFalse(PackageShim.isRuntime(PermissionInfo.PROTECTION_SIGNATURE));
        // WRITE_SECURE_SETTINGS: "pm grant" hands it out, a runtime permission it is not.
        assertFalse(PackageShim.isRuntime(PermissionInfo.PROTECTION_SIGNATURE
                | PermissionInfo.PROTECTION_FLAG_PRIVILEGED | PermissionInfo.PROTECTION_FLAG_DEVELOPMENT));
        // PROTECTION_INTERNAL
        assertFalse(PackageShim.isRuntime(4));
    }

    interface InstallExisting7 {
        int installExistingPackageAsUser(String packageName, int userId);
    }

    interface InstallExisting8 {
        int installExistingPackageAsUser(String packageName, int userId, int installFlags, int installReason);
    }

    interface InstallExisting10 {
        int installExistingPackageAsUser(String packageName, int userId, int installFlags, int installReason,
                java.util.List<String> whitelistedRestrictedPermissions);
    }

    @Test
    public void installExistingMatchesEveryAndroidVersionWithItsArguments() {
        String[] signatures = PackageShim.INSTALL_EXISTING_SIGNATURES;
        int v10 = HiddenMethod.select(InstallExisting10.class, "installExistingPackageAsUser", signatures);
        int v8 = HiddenMethod.select(InstallExisting8.class, "installExistingPackageAsUser", signatures);
        int v7 = HiddenMethod.select(InstallExisting7.class, "installExistingPackageAsUser", signatures);
        assertEquals(0, v10);
        assertEquals(1, v8);
        assertEquals(2, v7);
        assertEquals(5, PackageShim.installExistingArgs(v10, "a.b", 10).length);
        assertEquals(4, PackageShim.installExistingArgs(v8, "a.b", 10).length);
        assertEquals(2, PackageShim.installExistingArgs(v7, "a.b", 10).length);
        // The user always follows the package.
        assertEquals(10, PackageShim.installExistingArgs(v10, "a.b", 10)[1]);
    }
}
