package rikka.shizuku.server;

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
