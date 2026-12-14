package rikka.shizuku.server;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class TimedGrantsTest {

    private final TimedGrants grants = new TimedGrants();

    @Test
    public void unknownUidIsNeitherActiveNorExpired() {
        assertFalse(grants.isActive(10001, 0));
        assertFalse(grants.expire(10001, Long.MAX_VALUE));
    }

    @Test
    public void grantIsActiveUntilTheDeadline() {
        grants.put(10001, 100);
        assertTrue(grants.isActive(10001, 99));
        assertFalse(grants.isActive(10001, 100));
        assertFalse(grants.isActive(10002, 99));
    }

    @Test
    public void expireDropsOnlyADueGrantAndReportsItOnce() {
        grants.put(10001, 100);
        assertFalse(grants.expire(10001, 99));
        assertTrue(grants.isActive(10001, 99));
        assertTrue(grants.expire(10001, 100));
        assertFalse(grants.expire(10001, 100));
    }

    @Test
    public void laterGrantReplacesTheDeadline() {
        grants.put(10001, 100);
        grants.put(10001, 200);
        // The timer of the first grant fires here and must not end the second one.
        assertFalse(grants.expire(10001, 100));
        assertTrue(grants.isActive(10001, 150));
        assertTrue(grants.expire(10001, 200));
    }

    @Test
    public void removedGrantNeverExpires() {
        grants.put(10001, 100);
        grants.remove(10001);
        assertFalse(grants.isActive(10001, 50));
        // A permanent grant replaced it, so the old timer must not take the access back.
        assertFalse(grants.expire(10001, 100));
    }

    @Test
    public void timerLooksAgainAfterAMinuteAtMostAndStopsWithoutGrants() {
        assertEquals(-1, grants.nextCheckDelay(0));
        grants.put(10001, 3600_000);
        assertEquals(TimedGrants.CHECK_INTERVAL, grants.nextCheckDelay(0));
        grants.put(10002, 5_000);
        assertEquals(5_000, grants.nextCheckDelay(0));
        // Past the deadline, as after deep sleep: look again at once.
        assertEquals(0, grants.nextCheckDelay(6_000));
        assertEquals(java.util.Collections.singletonList(10002), grants.due(6_000));
        assertTrue(grants.expire(10002, 6_000));
        assertEquals(TimedGrants.CHECK_INTERVAL, grants.nextCheckDelay(6_000));
        grants.remove(10001);
        assertEquals(-1, grants.nextCheckDelay(6_000));
    }

    @Test
    public void remainingTimeIsReportedAsFlagWithSeconds() {
        assertEquals(0, grants.remaining(10001, 0));
        assertEquals(0, TimedGrants.flags(0));
        grants.put(10001, 3600_000);
        int flags = TimedGrants.flags(grants.remaining(10001, 500));
        assertEquals(ServerConstants.FLAG_TIMED, flags & ServerConstants.FLAG_TIMED);
        assertEquals(0, flags & ConfigManager.MASK_PERMISSION);
        assertEquals(3600, flags >>> ServerConstants.TIMED_SECONDS_SHIFT);
        assertEquals(0, TimedGrants.flags(grants.remaining(10001, 3600_000)));
        assertTrue(TimedGrants.flags(Long.MAX_VALUE) > 0);
    }

    @Test
    public void overflowedDeadlineCountsAsExpired() {
        grants.put(10001, Long.MAX_VALUE + 1000);
        assertFalse(grants.isActive(10001, 0));
        assertTrue(grants.expire(10001, 0));
    }
}
