package rikka.shizuku.server;

import static org.junit.Assert.assertEquals;
import static rikka.shizuku.server.ConfigManager.FLAG_ALLOWED;
import static rikka.shizuku.server.ConfigManager.FLAG_DENIED;

import org.junit.Test;

public class GrantSyncTest {

    @Test
    public void storedDenialSurvivesTheStart() {
        assertEquals(FLAG_DENIED, GrantSync.flags(FLAG_DENIED, false, true));
    }

    @Test
    public void grantWithoutRuntimePermissionIsDropped() {
        assertEquals(0, GrantSync.flags(FLAG_ALLOWED, false, true));
        assertEquals(0, GrantSync.flags(0, false, true));
    }

    @Test
    public void runtimePermissionGrants() {
        assertEquals(FLAG_ALLOWED, GrantSync.flags(0, true, true));
        assertEquals(FLAG_ALLOWED, GrantSync.flags(FLAG_DENIED, true, true));
    }

    @Test
    public void unreliableCheckKeepsWhatIsStored() {
        assertEquals(FLAG_ALLOWED, GrantSync.flags(FLAG_ALLOWED, false, false));
        assertEquals(FLAG_DENIED, GrantSync.flags(FLAG_DENIED, false, false));
        assertEquals(0, GrantSync.flags(0, false, false));
    }
}
