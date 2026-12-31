package rikka.shizuku.server;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static rikka.shizuku.TsuyuConstants.SCOPE_APP_OPS;
import static rikka.shizuku.TsuyuConstants.SCOPE_BINDER;
import static rikka.shizuku.TsuyuConstants.SCOPE_EVENT_APP_OPS;
import static rikka.shizuku.TsuyuConstants.SCOPE_PACKAGES;
import static rikka.shizuku.TsuyuConstants.SCOPE_SHELL;
import static rikka.shizuku.TsuyuConstants.SCOPE_USER_SERVICE;

import org.junit.Test;

import java.io.StringReader;
import java.util.Arrays;
import java.util.Collections;

import rikka.shizuku.ShizukuApiConstants;

public class ScopesTest {

    @Test
    public void appThatWasNeverLimitedMayUseEverything() {
        assertTrue(Scopes.allows(null, SCOPE_BINDER));
        assertTrue(Scopes.allows(null, SCOPE_EVENT_APP_OPS));
        // Also what a later version adds.
        assertTrue(Scopes.allows(null, 1 << 20));
        assertTrue(Scopes.allows(Scopes.ALL, SCOPE_EVENT_APP_OPS));
    }

    @Test
    public void limitedAppMayUseOnlyItsScopes() {
        int stored = SCOPE_PACKAGES | SCOPE_APP_OPS;
        assertTrue(Scopes.allows(stored, SCOPE_PACKAGES));
        assertTrue(Scopes.allows(stored, SCOPE_APP_OPS));
        assertFalse(Scopes.allows(stored, SCOPE_BINDER));
        assertFalse(Scopes.allows(stored, SCOPE_SHELL));
        assertFalse(Scopes.allows(0, SCOPE_PACKAGES));
        // What a later version adds is not given to an app the user limited.
        assertFalse(Scopes.allows(Scopes.ALL, 1 << 20));
        // A call that needs no scope.
        assertTrue(Scopes.allows(0, 0));
    }

    @Test
    public void everyScopeIsAllowedAndTakenAwayAlone() {
        assertEquals(11, Integer.bitCount(Scopes.ALL));
        for (int scope = 1; scope <= Scopes.ALL; scope <<= 1) {
            assertTrue(Scopes.allows(scope, scope));
            assertFalse(Scopes.allows(Scopes.ALL & ~scope, scope));
        }
    }

    @Test
    public void namedServicesAreTheOnlyOnes() {
        assertTrue(Scopes.allowsService(null, "android.os.IPowerManager"));
        assertTrue(Scopes.allowsService(Collections.emptyList(), "android.os.IPowerManager"));
        assertTrue(Scopes.allowsService(Collections.emptyList(), null));
        assertTrue(Scopes.allowsService(Arrays.asList("android.content.pm.IPackageManager"), "android.content.pm.IPackageManager"));
        assertFalse(Scopes.allowsService(Arrays.asList("android.content.pm.IPackageManager"), "android.os.IPowerManager"));
        // No prefix or pattern match, and a binder without an interface is none of the named ones.
        assertFalse(Scopes.allowsService(Arrays.asList("android.content.pm.IPackageManager"), "android.content.pm.IPackageManagerNative"));
        assertFalse(Scopes.allowsService(Arrays.asList("android.content.pm.IPackageManager"), null));
    }

    @Test
    public void onlyTakingSomethingAwayEndsWhatRuns() {
        assertFalse(Scopes.reduces(null, null));
        assertFalse(Scopes.reduces(SCOPE_PACKAGES, null));
        assertFalse(Scopes.reduces(SCOPE_PACKAGES, SCOPE_PACKAGES | SCOPE_SHELL));
        assertTrue(Scopes.reduces(null, Scopes.ALL & ~SCOPE_SHELL));
        assertTrue(Scopes.reduces(SCOPE_PACKAGES | SCOPE_SHELL, SCOPE_PACKAGES));
        assertTrue(Scopes.reduces(SCOPE_PACKAGES, SCOPE_SHELL));
    }

    @Test
    public void limitingAnAppWithoutAccessEndsNothing() {
        // The template for new apps limits an app that waits for the answer to its request.
        assertFalse(Scopes.endsUse(true, false, false, false));
        assertTrue(Scopes.endsUse(true, true, false, false));
        assertTrue(Scopes.endsUse(true, false, true, false));
        assertTrue(Scopes.endsUse(true, false, false, true));
        assertFalse(Scopes.endsUse(false, true, true, true));
    }

    @Test
    public void namingFewerServicesTakesSomethingAway() {
        String pm = "android.content.pm.IPackageManager";
        String power = "android.os.IPowerManager";
        assertFalse(Scopes.reducesServices(null, null));
        assertFalse(Scopes.reducesServices(Arrays.asList(pm), null));
        assertFalse(Scopes.reducesServices(Arrays.asList(pm), Collections.emptyList()));
        assertFalse(Scopes.reducesServices(Arrays.asList(pm), Arrays.asList(power, pm)));
        assertTrue(Scopes.reducesServices(null, Arrays.asList(pm)));
        assertTrue(Scopes.reducesServices(Collections.emptyList(), Arrays.asList(pm)));
        assertTrue(Scopes.reducesServices(Arrays.asList(pm, power), Arrays.asList(pm)));
        assertTrue(Scopes.reducesServices(Arrays.asList(pm), Arrays.asList(power)));
    }

    @Test
    public void usesOfTheShizukuApiHaveTheirScope() {
        assertEquals(SCOPE_BINDER, Scopes.ofUse(""));
        assertEquals(SCOPE_SHELL, Scopes.ofUse(ServerConstants.ACCESS_SHELL));
        assertEquals(SCOPE_USER_SERVICE, Scopes.ofUse(ServerConstants.ACCESS_USER_SERVICE));
    }

    @Test
    public void settingASystemPropertyNeedsTheShellScope() {
        String used = Scopes.usedName(ServerConstants.TRANSACTION_setSystemProperty);
        assertEquals(ServerConstants.ACCESS_SHELL, used);
        assertFalse(Scopes.allows(SCOPE_PACKAGES, Scopes.ofUse(used)));
        assertTrue(Scopes.allows(SCOPE_SHELL, Scopes.ofUse(used)));
        assertEquals(ServerConstants.ACCESS_SHELL, Scopes.usedName(ServerConstants.TRANSACTION_newProcess));
        assertEquals(ServerConstants.ACCESS_USER_SERVICE, Scopes.usedName(ServerConstants.TRANSACTION_addUserService));
        assertEquals("", Scopes.usedName(ShizukuApiConstants.BINDER_TRANSACTION_transact));
        // Reading a property, for one.
        assertNull(Scopes.usedName(ServerConstants.TRANSACTION_setSystemProperty - 1));
    }

    @Test
    public void namedServicesAreLimitedInCountAndLength() {
        assertTrue(Scopes.validServices(null));
        assertTrue(Scopes.validServices(Collections.emptyList()));
        assertTrue(Scopes.validServices(Collections.nCopies(Scopes.MAX_SERVICES, "android.content.pm.IPackageManager")));
        assertFalse(Scopes.validServices(Collections.nCopies(Scopes.MAX_SERVICES + 1, "a")));
        assertFalse(Scopes.validServices(Collections.singletonList(null)));
        assertTrue(Scopes.validServices(Collections.singletonList(String.join("", Collections.nCopies(Scopes.MAX_SERVICE_LENGTH, "a")))));
        assertFalse(Scopes.validServices(Collections.singletonList(String.join("", Collections.nCopies(Scopes.MAX_SERVICE_LENGTH + 1, "a")))));
    }

    @Test
    public void olderConfigHasNoLimitsAndNewOneKeepsThem() {
        ShizukuConfig old = ShizukuConfig.parse(new StringReader(
                "{\"version\":3,\"packages\":[{\"uid\":10123,\"flags\":2,\"packages\":[\"com.example.app\"]}]}"));
        assertNull(old.packages.get(0).scopes);
        assertNull(old.packages.get(0).services);
        assertTrue(Scopes.allows(old.packages.get(0).scopes, SCOPE_SHELL));
        ShizukuConfig limited = ShizukuConfig.parse(new StringReader("{\"version\":3,\"packages\":[{\"uid\":10123,\"flags\":2,"
                + "\"packages\":[\"com.example.app\"],\"scopes\":9,\"services\":[\"android.content.pm.IPackageManager\"]}]}"));
        assertEquals(Integer.valueOf(SCOPE_BINDER | SCOPE_PACKAGES), limited.packages.get(0).scopes);
        assertEquals(Collections.singletonList("android.content.pm.IPackageManager"), limited.packages.get(0).services);
    }

    @Test
    public void appReachesOnlyTheUserItRunsIn() {
        assertTrue(Scopes.ownUser(10123, 0));
        assertFalse(Scopes.ownUser(10123, 10));
        assertTrue(Scopes.ownUser(1010123, 10));
        assertFalse(Scopes.ownUser(1010123, 0));
        // "All users" and "the current user" are no user of an app.
        assertFalse(Scopes.ownUser(10123, -1));
        assertFalse(Scopes.ownUser(1010123, -2));
    }

    @Test
    public void managerOfAnotherUserManagesOnlyItsOwnApps() {
        assertTrue(Scopes.managerMayManage(10100, 10200));
        assertTrue(Scopes.managerMayManage(10100, 1010200));
        assertTrue(Scopes.managerMayManage(1010100, 1010200));
        assertFalse(Scopes.managerMayManage(1010100, 10200));
        assertFalse(Scopes.managerMayManage(1010100, 1110200));
        assertFalse(Scopes.managerMayManage(1010100, 0));
    }
}
