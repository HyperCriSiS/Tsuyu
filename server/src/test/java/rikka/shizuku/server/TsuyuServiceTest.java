package rikka.shizuku.server;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import rikka.shizuku.TsuyuConstants;

public class TsuyuServiceTest {

    @Test
    public void packageNamesAreCheckedBeforeTheSystemIsAsked() {
        assertTrue(TsuyuService.isPackageName("com.example.app"));
        assertTrue(TsuyuService.isPackageName("android"));
        assertTrue(TsuyuService.isPackageName("a_b.c1"));
        assertFalse(TsuyuService.isPackageName(null));
        assertFalse(TsuyuService.isPackageName(""));
        assertFalse(TsuyuService.isPackageName("../data"));
        assertFalse(TsuyuService.isPackageName("com..app"));
        assertFalse(TsuyuService.isPackageName("1com.app"));
        assertFalse(TsuyuService.isPackageName("com.app; rm"));
        assertFalse(TsuyuService.isPackageName("a" + ".b".repeat(200)));
    }

    @Test
    public void installerStatusesMapToResults() {
        assertEquals(TsuyuConstants.RESULT_OK, TsuyuService.ofStatus(0));
        // STATUS_FAILURE_INVALID: for example APK files of another package. Nothing was changed.
        assertEquals(TsuyuConstants.RESULT_INVALID, TsuyuService.ofStatus(4));
        assertEquals(TsuyuConstants.RESULT_FAILED, TsuyuService.ofStatus(1));
        assertEquals(TsuyuConstants.RESULT_FAILED, TsuyuService.ofStatus(5));
        assertEquals(TsuyuConstants.RESULT_FAILED, TsuyuService.ofStatus(-1));
    }

    @Test
    public void everyScopeIsInAll() {
        for (int scope : new int[]{TsuyuConstants.SCOPE_INSTALL, TsuyuConstants.SCOPE_APP_DATA, TsuyuConstants.SCOPE_PACKAGES}) {
            assertEquals(scope, Scopes.ALL & scope);
        }
        assertEquals(0, Scopes.ALL & (TsuyuConstants.SCOPE_APP_DATA << 1));
    }

    @Test
    public void installsTakeOnlyRegularFilesWithinTheLimits() {
        assertTrue(TsuyuService.validSizes(new long[]{1000, 2000}));
        assertFalse(TsuyuService.validSizes(new long[0]));
        // A pipe or socket has no size.
        assertFalse(TsuyuService.validSizes(new long[]{1000, -1}));
        assertFalse(TsuyuService.validSizes(new long[]{0}));
        assertFalse(TsuyuService.validSizes(new long[]{TsuyuService.MAX_INSTALL_BYTES, 1}));
        assertTrue(TsuyuService.validSizes(new long[]{TsuyuService.MAX_INSTALL_BYTES}));
        assertFalse(TsuyuService.validSizes(new long[TsuyuService.MAX_APKS + 1]));
    }

    @Test
    public void aBackupFromApi1KeepsAnUnlimitedAppUnlimited() {
        assertEquals(Scopes.ALL, Scopes.fromBackup(Scopes.ALL_API_1));
        assertEquals(Scopes.ALL, Scopes.fromBackup(Scopes.ALL));
        int limited = Scopes.ALL_API_1 & ~TsuyuConstants.SCOPE_SHELL;
        assertEquals(limited, Scopes.fromBackup(limited));
        assertEquals(0, Scopes.fromBackup(0));
    }
}
