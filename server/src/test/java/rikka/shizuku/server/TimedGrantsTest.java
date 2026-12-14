package rikka.shizuku.server;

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
    public void overflowedDeadlineCountsAsExpired() {
        grants.put(10001, Long.MAX_VALUE + 1000);
        assertFalse(grants.isActive(10001, 0));
        assertTrue(grants.expire(10001, 0));
    }
}
