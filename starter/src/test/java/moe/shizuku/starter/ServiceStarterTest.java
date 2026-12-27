package moe.shizuku.starter;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class ServiceStarterTest {

    @Test
    public void theTokenIsPipedInAndOnNoCommandLine() {
        String cmd = ServiceStarter.commandForUserService("/system/bin/app_process", "/data/app/base.apk",
                "moe.shizuku.privileged.api", "id-1", "token-1", "com.example", "com.example.Service", "service", 10123, false);

        assertTrue(cmd, cmd.startsWith("echo 'token-1' | CLASSPATH='/data/app/base.apk' " + ServiceStarter.TOKEN_ENV + "='id-1' /system/bin/app_process "));
        assertEquals(cmd, cmd.indexOf("token-1"), cmd.lastIndexOf("token-1"));
        assertTrue(cmd, cmd.endsWith(" --uid=10123 &"));
    }

    @Test
    public void whatTheAppChoosesStaysOneWord() {
        String cmd = ServiceStarter.commandForUserService("/system/bin/app_process", "/data/app/base.apk",
                "moe.shizuku.privileged.api", "id-1", "token-1", "com.example", "a'; b", "it's $(c) & d", 10123, true);

        assertTrue(cmd, cmd.contains(" --nice-name='com.example:it'\\''s $(c) & d' "));
        assertTrue(cmd, cmd.contains(" --class='a'\\''; b' "));
        assertTrue(cmd, cmd.endsWith(" --debug-name='com.example:it'\\''s $(c) & d' &"));
    }
}
