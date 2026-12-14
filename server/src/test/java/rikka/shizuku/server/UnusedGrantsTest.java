package rikka.shizuku.server;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class UnusedGrantsTest {

    private static final long DAY = UnusedGrants.DAY;
    private static final long USED = UnusedGrants.MIN_TIME + DAY;

    @Test
    public void grantIsUnusedOnlyAfterThePeriod() {
        assertFalse(UnusedGrants.isUnused(USED, USED + 30 * DAY, 30));
        assertTrue(UnusedGrants.isUnused(USED, USED + 30 * DAY + 1, 30));
        assertFalse(UnusedGrants.isUnused(USED, USED + 30 * DAY + 1, 90));
        assertTrue(UnusedGrants.isUnused(USED, USED + 90 * DAY + 1, 90));
    }

    @Test
    public void downtimeIsAddedToTheLastUse() {
        // Used, then the server ran 2 more days, then it was down for 50.
        long stopped = USED + 2 * DAY;
        long now = stopped + 50 * DAY;
        long lastUsed = UnusedGrants.afterDowntime(USED, stopped, now);
        assertEquals(USED + 50 * DAY, lastUsed);
        assertFalse(UnusedGrants.isUnused(lastUsed, now, 30));
        assertTrue(UnusedGrants.isUnused(lastUsed, now + 28 * DAY + 1, 30));
    }

    @Test
    public void grantStartsCountingNowWithoutAValidTimeOfTheLastRun() {
        long now = USED + 50 * DAY;
        assertEquals(now, UnusedGrants.afterDowntime(USED, 0, now));
        assertEquals(now, UnusedGrants.afterDowntime(USED, now + DAY, now));
    }

    @Test
    public void downtimeNeverMovesTheLastUseBackOrPastNow() {
        long now = USED + 50 * DAY;
        assertEquals(now, UnusedGrants.afterDowntime(now - 1, USED, now));
        assertEquals(now + DAY, UnusedGrants.afterDowntime(now + DAY, USED, now));
        // Without a time of the last use, or with a clock that is not set, nothing changes.
        assertEquals(0, UnusedGrants.afterDowntime(0, USED, now));
        assertEquals(USED, UnusedGrants.afterDowntime(USED, USED, 0));
    }

    @Test
    public void nothingIsUnusedWhileTurnedOff() {
        assertFalse(UnusedGrants.isUnused(USED, USED + 1000 * DAY, 0));
    }

    @Test
    public void grantWithoutAValidTimeIsKept() {
        assertFalse(UnusedGrants.isUnused(0, USED + 1000 * DAY, 30));
        assertFalse(UnusedGrants.isUnused(UnusedGrants.MIN_TIME - 1, USED + 1000 * DAY, 30));
    }

    @Test
    public void grantIsKeptWhileTheClockIsBehindTheLastUse() {
        assertFalse(UnusedGrants.isUnused(USED, USED - 100 * DAY, 30));
        assertFalse(UnusedGrants.isUnused(USED, 0, 30));
    }
}
