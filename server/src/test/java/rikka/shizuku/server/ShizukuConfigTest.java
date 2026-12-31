package rikka.shizuku.server;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import com.google.gson.Gson;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.StringReader;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.Collections;

public class ShizukuConfigTest {

    @Rule
    public final TemporaryFolder folder = new TemporaryFolder();

    /** One would end every start of the server. */
    @Test
    public void emptyEntriesAreDropped() {
        ShizukuConfig config = parse("{\"version\":3,\"packages\":[null,{\"uid\":10123,\"flags\":2,\"packages\":[null,\"com.example.app\"],"
                + "\"signers\":[null],\"services\":[null]}],\"timed\":[null,{\"uid\":10124,\"signers\":[null]}]}");
        assertEquals(1, config.packages.size());
        assertEquals(java.util.Collections.singletonList("com.example.app"), config.packages.get(0).packages);
        assertTrue(config.packages.get(0).signers.isEmpty());
        assertTrue(config.packages.get(0).services.isEmpty());
        assertEquals(1, config.timed.size());
        assertTrue(config.timed.get(0).signers.isEmpty());
    }

    private static ShizukuConfig parse(String json) {
        return ShizukuConfig.parse(new StringReader(json));
    }

    @Test
    public void damagedOrEmptyFileIsNoConfig() {
        assertNull(parse(""));
        assertNull(parse("{\"version\":3,\"packages\":[{\"uid\":10123,\"fl"));
        assertNull(parse("not json"));
    }

    @Test
    public void unreadConfigIsMarkedAndNeverWritten() {
        ShizukuConfig config = ShizukuConfig.notLoaded();
        assertFalse(config.loaded);
        assertTrue(config.packages.isEmpty());
        assertFalse(new Gson().toJson(config).contains("loaded"));
        // A change in memory does not make the unread file writable.
        config.packages.add(new ShizukuConfig.PackageEntry(10123, ConfigManager.FLAG_ALLOWED));
        assertFalse(config.loaded);
        assertTrue(parse("{\"version\":3,\"packages\":[]}").loaded);
    }

    @Test
    public void damagedFileGoesAsideAndWhatFollowsIsStoredAgain() throws Exception {
        File file = new File(folder.getRoot(), "shizuku.json");
        File aside = new File(folder.getRoot(), "shizuku.json.damaged");
        Files.write(file.toPath(), "{\"version\":3,\"pack".getBytes());
        Files.write(aside.toPath(), "older".getBytes());

        ShizukuConfig config = ShizukuConfig.inPlaceOf(file);
        assertTrue("the manager has to tell", config.grantsLost);
        assertTrue(config.loaded);
        assertTrue(config.packages.isEmpty());
        // An older version would take over every runtime permission as a grant.
        assertEquals(ShizukuConfig.LATEST_VERSION, config.version);
        assertFalse(file.exists());
        assertEquals("{\"version\":3,\"pack", new String(Files.readAllBytes(aside.toPath())));
    }

    @Test
    public void fileFromBeforeVersionsStillReads() {
        ShizukuConfig config = parse("{\"packages\":[{\"uid\":10123,\"flags\":2,\"packages\":[\"com.example.app\"]}]}");
        assertEquals(0, config.version);
        assertEquals(10123, config.packages.get(0).uid);
        assertTrue(config.packages.get(0).isAllowed());
    }

    @Test
    public void timedGrantsAreStoredAndMissingInOlderFiles() {
        assertNull(parse("{\"version\":3,\"packages\":[]}").timed);
        ShizukuConfig config = parse("{\"version\":3,\"packages\":[],\"bootId\":\"b\","
                + "\"timed\":[{\"uid\":10123,\"elapsed\":500,\"wall\":10500,\"signers\":[\"ab\"]}]}");
        assertEquals("b", config.bootId);
        assertEquals(10123, config.timed.get(0).uid);
        assertEquals(500, config.timed.get(0).elapsed);
        assertEquals(10500, config.timed.get(0).wall);
        assertEquals(Collections.singletonList("ab"), config.timed.get(0).signers);
    }

    @Test
    public void secondPackageOfASharedUidIsAddedOnce() {
        ShizukuConfig.PackageEntry entry = new ShizukuConfig.PackageEntry(10123, ConfigManager.FLAG_ALLOWED);
        assertTrue(entry.addPackages(Collections.singletonList("com.example.one")));
        assertTrue(entry.addPackages(Arrays.asList("com.example.one", "com.example.two")));
        assertFalse(entry.addPackages(Collections.singletonList("com.example.two")));
        assertFalse(entry.addPackages(null));
        assertEquals(Arrays.asList("com.example.one", "com.example.two"), entry.packages);
    }

    @Test
    public void blockedRequestsAreStoredAndOffInOlderFiles() {
        assertFalse(parse("{\"version\":3,\"packages\":[]}").blockRequests);
        ShizukuConfig config = new ShizukuConfig(new java.util.ArrayList<>());
        config.blockRequests = true;
        assertTrue(parse(new Gson().toJson(config)).blockRequests);
    }

    /** The server must know the setting before the manager sends it, which is after the first clients got their binder. */
    @Test
    public void serverReadsTheStoredBlockBeforeItSendsItsBinder() throws Exception {
        String source = new String(java.nio.file.Files.readAllBytes(java.nio.file.Paths.get(
                "src/main/java/rikka/shizuku/server/ShizukuService.java")), java.nio.charset.StandardCharsets.UTF_8);
        int read = source.indexOf("if (configManager.getBlockRequests()) {");
        assertTrue(read >= 0 && read < source.indexOf("sendBinderToClient();"));
        assertTrue(source.contains("configManager.setBlockRequests((usageOptions & ServerConstants.USAGE_OPTION_BLOCK_REQUESTS) != 0);"));
    }
}
