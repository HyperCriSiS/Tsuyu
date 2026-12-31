package rikka.shizuku.server;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class StartsWithoutEnvironmentTest {

    private static final String FORMAT = "Cannot run program \"/data/local/tmp/a.sh\": error=8, Exec format error";

    @Test
    public void onlyAScriptWithoutInterpreterOnOldAndroidLosesItsMark() {
        assertTrue(Service.startsWithoutEnvironment(null, 27, FORMAT));
        assertFalse(Service.startsWithoutEnvironment(null, 28, FORMAT));
        assertFalse(Service.startsWithoutEnvironment(new String[]{"A=b"}, 27, FORMAT));
        assertFalse(Service.startsWithoutEnvironment(null, 27, "error=2, No such file or directory"));
        assertFalse(Service.startsWithoutEnvironment(null, 27, null));
    }
}
