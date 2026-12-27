package rikka.shizuku.server;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

public class RemovedAppsTest {

    private static final int MAIN = 10123;
    private static final int PROFILE = 1010123;
    private static final List<Integer> BOTH = Arrays.asList(0, 10);
    private static final List<Integer> MAIN_ONLY = Collections.singletonList(0);
    private static final List<String> APP = Collections.singletonList("com.example.app");

    @Test
    public void anAppGoesWithItsProfileAlthoughTheMainUserStillHasIt() {
        assertTrue(RemovedApps.isGone(PROFILE, MAIN_ONLY, APP));
        assertFalse(RemovedApps.isGone(MAIN, MAIN_ONLY, APP));
        assertFalse(RemovedApps.isGone(PROFILE, BOTH, APP));
    }

    @Test
    public void anAppWithoutAPackageIsGone() {
        assertTrue(RemovedApps.isGone(PROFILE, BOTH, Collections.emptyList()));
        assertTrue(RemovedApps.isGone(MAIN, BOTH, Collections.emptyList()));
    }

    @Test
    public void whatTheSystemDoesNotAnswerIsStillThere() {
        assertFalse(RemovedApps.isGone(PROFILE, null, APP));
        assertFalse(RemovedApps.isGone(PROFILE, Collections.emptyList(), APP));
        assertFalse(RemovedApps.isGone(PROFILE, BOTH, null));
        assertFalse(RemovedApps.isGone(MAIN, null, null));
    }

    @Test
    public void anEntryStaysWhileTheSystemDoesNotAnswer() {
        // There is no system in this test.
        assertNull(RemovedApps.packages(MAIN));
        assertFalse(RemovedApps.isStale(MAIN, APP, BOTH, null));
        assertFalse(RemovedApps.isStale(PROFILE, APP, null, null));
    }

    @Test
    public void anEntryGoesWithItsApp() {
        assertFalse(RemovedApps.isStale(MAIN, APP, BOTH, Arrays.asList("com.example.other", "com.example.app")));
        assertTrue(RemovedApps.isStale(MAIN, APP, BOTH, Collections.emptyList()));
        assertTrue(RemovedApps.isStale(PROFILE, APP, MAIN_ONLY, APP));
        // The UID was given to another app.
        assertTrue(RemovedApps.isStale(MAIN, APP, BOTH, Collections.singletonList("com.example.other")));
    }
}
