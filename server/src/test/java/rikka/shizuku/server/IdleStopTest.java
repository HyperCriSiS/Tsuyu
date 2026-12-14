package rikka.shizuku.server;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class IdleStopTest {

    private static final long TIMEOUT = 15 * 60_000L;

    @Test
    public void busyServerLooksAgainSoon() {
        assertEquals(IdleStop.BUSY_CHECK_MS, IdleStop.delay(TIMEOUT, true, 0, 10 * TIMEOUT));
        assertEquals(1000, IdleStop.delay(1000, true, 0, 10 * TIMEOUT));
    }

    @Test
    public void idleServerWaitsForTheRestOfTheTimeout() {
        assertEquals(TIMEOUT - 1000, IdleStop.delay(TIMEOUT, false, 5000, 6000));
        assertEquals(1, IdleStop.delay(TIMEOUT, false, 5000, 5000 + TIMEOUT - 1));
    }

    @Test
    public void idleForTheWholeTimeoutStops() {
        assertEquals(0, IdleStop.delay(TIMEOUT, false, 5000, 5000 + TIMEOUT));
        assertEquals(0, IdleStop.delay(TIMEOUT, false, 5000, 5000 + 3 * TIMEOUT));
    }

    @Test
    public void aCallRestartsTheWait() {
        long now = 5000 + TIMEOUT;
        assertEquals(TIMEOUT - 2000, IdleStop.delay(TIMEOUT, false, now - 2000, now));
    }

    @Test
    public void aRunningOrSleepingChildIsLive() {
        assertTrue(IdleStop.isLiveChild("4321 (sh) S 1234 4321 0 0 -1 4194560", 1234));
        assertTrue(IdleStop.isLiveChild("4321 (sleep) R 1234 4321 0", 1234));
    }

    @Test
    public void anExitedChildOrAnotherParentIsNot() {
        assertFalse(IdleStop.isLiveChild("4321 (sh) Z 1234 4321 0", 1234));
        assertFalse(IdleStop.isLiveChild("4321 (sh) S 1 4321 0", 1234));
        assertFalse(IdleStop.isLiveChild("4321 (sh) S 12345 4321 0", 1234));
    }

    @Test
    public void theProcessNameMayContainAnything() {
        assertTrue(IdleStop.isLiveChild("4321 (a) Z 9 (b c) S 1234 4321 0", 1234));
        assertFalse(IdleStop.isLiveChild("4321 (x) S 1234 1) S 1 4321 0", 1234));
    }

    @Test
    public void aBrokenLineIsNoChild() {
        assertFalse(IdleStop.isLiveChild("", 1234));
        assertFalse(IdleStop.isLiveChild("4321 (sh) S", 1234));
    }
}
