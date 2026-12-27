package rikka.shizuku.server;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.Collections;
import java.util.HashMap;
import java.util.Map;

public class TimedGrantsTest {

    /** What a restart of the server would find, by UID. */
    private final Map<Integer, Long> stored = new HashMap<>();
    private final TimedGrants grants = new TimedGrants(new TimedGrants.Store() {

        @Override
        public void putTimed(int uid, long deadline) {
            stored.put(uid, deadline);
        }

        @Override
        public void removeTimed(int uid) {
            stored.remove(uid);
        }
    }, Collections.emptyMap());

    @Test
    public void storeFollowsEveryChange() {
        grants.put(10001, 100);
        grants.put(10002, 200);
        assertEquals(2, stored.size());
        // An ended or revoked grant must not come back with the next start.
        assertTrue(grants.expire(10001, 100));
        grants.remove(10002);
        assertTrue(stored.isEmpty());
    }

    @Test
    public void restoredGrantsAreActive() {
        TimedGrants restored = new TimedGrants(null, Collections.singletonMap(10001, 100L));
        assertTrue(restored.isActive(10001, 99));
        assertFalse(restored.isActive(10001, 100));
    }

    @Test
    public void grantContinuesOnlyWithinTheSameBoot() {
        assertEquals(500, TimedGrants.restoredDeadline("a", "a", 500, 10_500, 100, 10_100));
        assertEquals(0, TimedGrants.restoredDeadline("a", "b", 500, 10_500, 100, 10_100));
        // Without a boot id nothing tells a reboot from a restart.
        assertEquals(0, TimedGrants.restoredDeadline(null, "a", 500, 10_500, 100, 10_100));
        assertEquals(0, TimedGrants.restoredDeadline("a", null, 500, 10_500, 100, 10_100));
        assertEquals(0, TimedGrants.restoredDeadline(null, null, 500, 10_500, 100, 10_100));
        assertEquals(0, TimedGrants.restoredDeadline("", "", 500, 10_500, 100, 10_100));
    }

    @Test
    public void restoredGrantNeverLastsLonger() {
        // Over by either clock.
        assertEquals(0, TimedGrants.restoredDeadline("a", "a", 500, 10_500, 500, 10_100));
        assertEquals(0, TimedGrants.restoredDeadline("a", "a", 500, 10_500, 100, 10_500));
        // The wall clock was set back: the time since boot still ends the grant when it was due.
        assertEquals(500, TimedGrants.restoredDeadline("a", "a", 500, 10_500, 100, 5_000));
        // The wall clock was set forward: the grant ends early and never late.
        assertEquals(300, TimedGrants.restoredDeadline("a", "a", 500, 10_500, 100, 10_300));
        // A damaged file with a deadline far away is cut by the other clock.
        assertEquals(500, TimedGrants.restoredDeadline("a", "a", Long.MAX_VALUE, 10_500, 100, 10_100));
    }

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
    public void grantIsOverFromTheDeadlineUntilItIsDropped() {
        grants.put(10001, 100);
        assertFalse(grants.isOver(10001, 99));
        assertTrue(grants.isOver(10001, 100));
        // An app that never had a timed grant has none that is over.
        assertFalse(grants.isOver(10002, 100));
        grants.expire(10001, 100);
        assertFalse(grants.isOver(10001, 100));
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
    public void grantEndsWithItsApp() {
        grants.put(10001, 100);
        grants.put(1010001, 100);
        assertEquals(Collections.singletonList(1010001), grants.dropGone(uid -> uid == 1010001));
        assertFalse(grants.isActive(1010001, 50));
        assertTrue(grants.isActive(10001, 50));
        assertEquals(Collections.singleton(10001), stored.keySet());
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
