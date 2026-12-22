package rikka.shizuku.server;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.Arrays;
import java.util.List;

import rikka.rish.ClientEnv;

public class UserServiceProcessesTest {

    private static final String MANAGER = "moe.shizuku.privileged.api";
    private static final String ENV = "PATH=/system/bin\0CLASSPATH=/data/app/~~a==/" + MANAGER + "-b==/base.apk\0"
            + "SHIZUKU_USER_SERVICE_TOKEN=token-1\0";
    private static final String STARTING = "/system/bin/app_process\0/system/bin\0--nice-name=com.example:sh\0"
            + "moe.shizuku.starter.ServiceStarter\0--manager=" + MANAGER + "\0--package=com.example\0";
    private static final String RENAMED = "com.example:sh\0\0\0\0\0\0";

    @Test
    public void matchesAUserServiceBeforeAndAfterTheRename() {
        assertTrue(UserServiceProcesses.isUserService(STARTING, ENV, MANAGER));
        assertTrue(UserServiceProcesses.isUserService(RENAMED, ENV, MANAGER));
    }

    @Test
    public void ignoresTheServerAndChildProcesses() {
        assertFalse(UserServiceProcesses.isUserService("shizuku_server\0\0\0", ENV, MANAGER));
        assertFalse(UserServiceProcesses.isUserService("sh\0", ENV, MANAGER));
        assertFalse(UserServiceProcesses.isUserService("logcat\0-s\0a:b\0", ENV, MANAGER));
        assertFalse(UserServiceProcesses.isUserService("", ENV, MANAGER));
    }

    @Test
    public void ignoresProcessesOfOtherOrigin() {
        assertFalse(UserServiceProcesses.isUserService(RENAMED, "PATH=/system/bin\0", MANAGER));
        assertFalse(UserServiceProcesses.isUserService(RENAMED, "CLASSPATH=/data/local/tmp/tool.jar\0", MANAGER));
        String debugBuild = "CLASSPATH=/data/app/~~a==/" + MANAGER + ".debug-b==/base.apk\0";
        assertFalse(UserServiceProcesses.isUserService(RENAMED, debugBuild, MANAGER));
        assertFalse(UserServiceProcesses.isUserService(STARTING, "", MANAGER));
    }

    @Test
    public void tokenMustMatchExactly() {
        assertTrue(UserServiceProcesses.hasToken(ENV, "token-1"));
        assertFalse(UserServiceProcesses.hasToken(ENV, "token-"));
        assertFalse(UserServiceProcesses.hasToken(ENV, "token-12"));
        assertFalse(UserServiceProcesses.hasToken("CLASSPATH=x\0", "token-1"));
    }

    @Test
    public void sweepNeedsSomeToken() {
        assertTrue(UserServiceProcesses.hasToken(ENV, null));
        // A client's own process that inherited the server environment and picked a similar name
        assertFalse(UserServiceProcesses.hasToken("CLASSPATH=/data/app/" + MANAGER + "-1/base.apk\0", null));
        assertFalse(UserServiceProcesses.hasToken("X_SHIZUKU_USER_SERVICE_TOKEN=a\0", null));
    }

    @Test
    public void findsWhatAnAppStarted() {
        assertTrue(UserServiceProcesses.isOfClient("PATH=/system/bin\0TSUYU_CLIENT_UID=10123\0", 10123));
        assertFalse(UserServiceProcesses.isOfClient("PATH=/system/bin\0TSUYU_CLIENT_UID=10123\0", 1012));
        assertFalse(UserServiceProcesses.isOfClient(ENV, 10123));
    }

    @Test
    public void marksWithTheUidOfTheCallerOnly() {
        assertArrayEquals(new String[]{"A=1", "TSUYU_CLIENT_UID=10123"},
                ClientEnv.mark(new String[]{"TSUYU_CLIENT_UID=10999", "A=1", "TSUYU_CLIENT_UID="}, 10123));
        // Without an environment of its own, the process gets that of the server, as before.
        List<String> inherited = Arrays.asList(ClientEnv.mark(null, 10123));
        assertEquals(System.getenv().size() + 1, inherited.size());
        assertEquals("TSUYU_CLIENT_UID=10123", inherited.get(inherited.size() - 1));
    }
}
