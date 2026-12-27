package rikka.shizuku.server;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static rikka.shizuku.server.ConfigManager.FLAG_ALLOWED;
import static rikka.shizuku.server.ConfigManager.FLAG_DENIED;
import static rikka.shizuku.server.ServerConstants.FLAG_CONFIG_ONLY;

import org.junit.Test;

public class GrantSyncTest {

    @Test
    public void storedDenialSurvivesTheStart() {
        assertEquals(FLAG_DENIED, GrantSync.flags(FLAG_DENIED, false, true, false));
        assertEquals(FLAG_DENIED, GrantSync.flags(FLAG_DENIED, false, true, true));
    }

    @Test
    public void storedGrantNeedsTheRuntimePermission() {
        assertEquals(FLAG_ALLOWED, GrantSync.flags(FLAG_ALLOWED, true, true, false));
        assertEquals(0, GrantSync.flags(FLAG_ALLOWED, false, true, false));
        assertEquals(0, GrantSync.flags(0, false, true, false));
    }

    @Test
    public void runtimePermissionAloneIsNoGrant() {
        assertEquals(0, GrantSync.flags(0, true, true, false));
        assertEquals(FLAG_DENIED, GrantSync.flags(FLAG_DENIED, true, true, false));
    }

    @Test
    public void firstStartAdoptsRuntimePermissions() {
        assertEquals(FLAG_ALLOWED, GrantSync.flags(0, true, true, true));
        assertEquals(FLAG_ALLOWED, GrantSync.flags(FLAG_DENIED, true, true, true));
        assertEquals(0, GrantSync.flags(FLAG_ALLOWED, false, true, true));
    }

    @Test
    public void configOnlyGrantSurvivesWithoutTheRuntimePermission() {
        int stored = FLAG_ALLOWED | FLAG_CONFIG_ONLY;
        assertEquals(stored, GrantSync.flags(stored, false, true, false));
        assertEquals(stored, GrantSync.flags(stored, true, true, false));
        assertEquals(stored, GrantSync.flags(stored, false, true, true));
        assertEquals(stored, GrantSync.flags(stored, false, false, false));
    }

    @Test
    public void configOnlyMarkAloneIsNoGrant() {
        assertEquals(0, GrantSync.flags(FLAG_CONFIG_ONLY, false, true, false));
        assertEquals(0, GrantSync.flags(FLAG_CONFIG_ONLY, true, true, false));
        assertEquals(FLAG_DENIED, GrantSync.flags(FLAG_DENIED | FLAG_CONFIG_ONLY, false, true, false));
        assertEquals(FLAG_ALLOWED, GrantSync.flags(FLAG_CONFIG_ONLY, true, true, true));
    }

    @Test
    public void unreliableCheckKeepsWhatIsStored() {
        assertEquals(FLAG_ALLOWED, GrantSync.flags(FLAG_ALLOWED, false, false, false));
        assertEquals(FLAG_DENIED, GrantSync.flags(FLAG_DENIED, false, false, false));
        assertEquals(0, GrantSync.flags(0, true, false, true));
    }

    @Test
    public void aPermissionThatWasThereAndIsGoneEndsTheAccess() {
        assertTrue(GrantSync.revokedInAndroid(FLAG_ALLOWED, true, false, true));
        assertFalse(GrantSync.revokedInAndroid(FLAG_ALLOWED, true, true, true));
        // The device never kept it, or tells nothing about it.
        assertFalse(GrantSync.revokedInAndroid(FLAG_ALLOWED, false, false, true));
        assertFalse(GrantSync.revokedInAndroid(FLAG_ALLOWED, true, false, false));
        // "Allow anyway" needs none, and without access there is nothing to end.
        assertFalse(GrantSync.revokedInAndroid(FLAG_ALLOWED | FLAG_CONFIG_ONLY, true, false, true));
        assertFalse(GrantSync.revokedInAndroid(FLAG_DENIED, true, false, true));
        assertFalse(GrantSync.revokedInAndroid(0, true, false, true));
    }

    @Test
    public void permissionChangeIsWrittenAtOnce() {
        assertTrue(GrantSync.permissionChanged(0, FLAG_ALLOWED));
        assertTrue(GrantSync.permissionChanged(FLAG_ALLOWED, 0));
        assertTrue(GrantSync.permissionChanged(FLAG_DENIED, FLAG_ALLOWED));
        assertFalse(GrantSync.permissionChanged(FLAG_ALLOWED, FLAG_ALLOWED));
        assertFalse(GrantSync.permissionChanged(FLAG_ALLOWED, FLAG_ALLOWED | 1));
    }
}
