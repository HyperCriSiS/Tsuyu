package rikka.shizuku.server;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.HashMap;
import java.util.Map;
import java.util.Set;

public class RunningPackagesTest {

    @Test
    public void aPackageRunsOnlyInTheUserOfItsProcess() {
        Map<Integer, Set<String>> running = new HashMap<>();
        RunningPackages.add(running, 10123, new String[]{"com.example.a", "com.example.shared"});
        RunningPackages.add(running, 1010456, new String[]{"com.example.b"});
        RunningPackages.add(running, 10789, null);

        assertTrue(RunningPackages.contains(running, "com.example.a", 0));
        assertTrue(RunningPackages.contains(running, "com.example.shared", 0));
        assertTrue(RunningPackages.contains(running, "com.example.b", 10));
        assertFalse(RunningPackages.contains(running, "com.example.a", 10));
        assertFalse(RunningPackages.contains(running, "com.example.b", 0));
        assertFalse(RunningPackages.contains(running, "com.example.c", 0));
        assertFalse(RunningPackages.contains(running, "com.example.a", 11));
    }

    @Test
    public void aListWithOnlyTheProcessesOfTheCallerHasNoApp() {
        assertFalse(RunningPackages.isApp(0));
        assertFalse(RunningPackages.isApp(1000));
        assertFalse(RunningPackages.isApp(2000));
        assertFalse(RunningPackages.isApp(1002000));
        assertTrue(RunningPackages.isApp(10123));
        assertTrue(RunningPackages.isApp(1010456));
    }

    @Test
    public void anUnknownListCountsEveryPackageAsRunning() {
        assertTrue(RunningPackages.contains(null, "com.example.a", 0));
    }
}
