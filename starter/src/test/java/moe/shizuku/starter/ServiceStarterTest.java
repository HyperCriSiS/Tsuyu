package moe.shizuku.starter;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;

public class ServiceStarterTest {

    @Test
    public void theTokenIsPipedInAndOnNoCommandLine() {
        String cmd = ServiceStarter.commandForUserService("/system/bin/app_process", "/data/app/base.apk",
                "moe.shizuku.privileged.api", "id-1", "token-1", "com.example", "com.example.Service", "service", 10123, false);

        assertTrue(cmd, cmd.startsWith("echo 'token-1' | CLASSPATH='/data/app/base.apk' " + ServiceStarter.TOKEN_ENV + "='id-1' /system/bin/app_process "));
        assertEquals(cmd, cmd.indexOf("token-1"), cmd.lastIndexOf("token-1"));
        assertTrue(cmd, cmd.endsWith(" --uid=10123 &"));
    }

    private static String repeat(String value, int times) {
        return new String(new char[times]).replace("\0", value);
    }

    /** What /proc/pid/cmdline holds, in bytes. */
    private static int commandLineLength(String cmd) {
        String args = cmd.substring(cmd.indexOf("/system/bin/app_process"), cmd.length() - " &".length());
        return args.replace("'\\''", "'").getBytes(StandardCharsets.UTF_8).length + 1;
    }

    @Test
    public void theShortCommandLineStaysShortWhateverTheNames() {
        String longPackage = "com.example." + repeat("a", 200);
        for (String suffix : new String[]{"service", repeat("s", 300), repeat("\u20ac", 300), repeat("\ud83d\ude00", 100)}) {
            String cmd = ServiceStarter.shortCommandForUserService("/system/bin/app_process32", "/data/app/base.apk",
                    "moe.shizuku.privileged.api", "id-1", "token-1", longPackage, longPackage + ".Service", suffix, 1010123, false);
            assertTrue(cmd, commandLineLength(cmd) <= 200);
            assertEquals(cmd, cmd.indexOf("token-1"), cmd.lastIndexOf("token-1"));
            assertTrue(cmd, cmd.contains(" | CLASSPATH='/data/app/base.apk' " + ServiceStarter.TOKEN_ENV + "='id-1' /system/bin/app_process32 /system/bin --nice-name='com.example.aaa"));
        }
    }

    @Test
    public void theShortCommandTellsTheSameAsTheLongOne() {
        String cmd = ServiceStarter.shortCommandForUserService("/system/bin/app_process", "/data/app/base.apk",
                "moe.shizuku.privileged.api", "id-1", "token-1", "com.example", "a'; b\\n", "it's\n$(c) & d %s", 1010123, true);
        String piped = cmd.substring("echo '".length(), cmd.indexOf("' | "));

        assertFalse(piped, piped.contains("'") || piped.contains("\\") || piped.contains("\n"));
        assertArrayEquals(new String[]{"--token=token-1", "--manager=moe.shizuku.privileged.api", "--package=com.example",
                        "--class=a'; b\\n", "--uid=1010123", "--debug-name=com.example:it's\n$(c) & d %s"},
                ServiceStarter.readDetails(new ByteArrayInputStream((piped + "\n").getBytes(StandardCharsets.UTF_8))));
        assertTrue(cmd, cmd.contains(" --nice-name='com.example:it'\\''s\n$(c) & d %s' moe.shizuku.starter.ServiceStarter &"));
    }

    @Test
    public void aShortCommandWithoutDetailsIsNoticedAtOnce() {
        assertNull(ServiceStarter.readDetails(new ByteArrayInputStream(new byte[0])));
    }

    @Test
    public void onlyOlderSamsungPhonesGetTheShortCommand() {
        assertTrue(ServiceStarter.needsShortCommand("samsung", 29));
        assertTrue(ServiceStarter.needsShortCommand("samsung", 33));
        assertFalse(ServiceStarter.needsShortCommand("samsung", 34));
        assertFalse(ServiceStarter.needsShortCommand("Google", 29));
        assertFalse(ServiceStarter.needsShortCommand(null, 29));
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
