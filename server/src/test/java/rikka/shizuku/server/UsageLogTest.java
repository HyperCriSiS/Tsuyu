package rikka.shizuku.server;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Before;
import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

public class UsageLogTest {

    private static final long WINDOW = UsageLog.ACTIVE_WINDOW;
    // Any time at which a new app, whose last use is 0, is not active.
    private static final long T = 1000 * WINDOW;

    private final UsageLog log = new UsageLog();

    @Before
    public void recordNames() {
        log.setNamesRecorded(true);
    }

    private boolean becomesActive(int uid, long now) {
        return (log.record(uid, "a", now) & UsageLog.BECAME_ACTIVE) != 0;
    }

    private boolean storeDue(int uid, long now) {
        return (log.record(uid, "a", now) & UsageLog.STORE_DUE) != 0;
    }

    private UsageLog.Access find(int uid, String name) {
        for (UsageLog.Access access : log.get(uid)) {
            if (access.name.equals(name)) {
                return access;
            }
        }
        return null;
    }

    @Test
    public void countsPerUidAndNameWithFirstAndLastTime() {
        log.record(10001, "a", 100);
        log.record(10001, "a", 200);
        log.record(10001, "b", 300);
        log.record(10002, "a", 400);

        assertEquals(2, log.get(10001).size());
        UsageLog.Access a = find(10001, "a");
        assertEquals(2, a.count);
        assertEquals(100, a.first);
        assertEquals(200, a.last);
        assertEquals(1, find(10002, "a").count);
        assertTrue(log.get(10003).isEmpty());
    }

    @Test
    public void nameUsedLongestAgoMakesRoomAtTheCap() {
        for (int i = 0; i < UsageLog.MAX_NAMES; i++) {
            log.record(10001, "n" + i, i);
        }
        log.record(10001, "n0", 1000);
        log.record(10001, "new", 1001);

        assertEquals(UsageLog.MAX_NAMES, log.get(10001).size());
        assertEquals(2, find(10001, "n0").count);
        assertEquals(null, find(10001, "n1"));
        assertEquals(1, find(10001, "new").count);
    }

    @Test
    public void longNameIsCut() {
        StringBuilder name = new StringBuilder();
        for (int i = 0; i <= UsageLog.MAX_NAME_LENGTH; i++) {
            name.append('a');
        }
        log.record(10001, name.toString(), 1);
        assertEquals(UsageLog.MAX_NAME_LENGTH, log.get(10001).get(0).name.length());
    }

    @Test
    public void appUsedLongestAgoMakesRoomAtTheCap() {
        for (int i = 0; i <= UsageLog.MAX_APPS; i++) {
            log.record(10000 + i, "a", i);
        }
        assertTrue(log.get(10000).isEmpty());
        assertEquals(1, log.get(10001).size());
        assertEquals(1, log.get(10000 + UsageLog.MAX_APPS).size());
    }

    @Test
    public void clearDropsTheNamesOfOneUid() {
        log.record(10001, "a", 1);
        log.record(10002, "a", 1);
        log.clear(10001);
        assertTrue(log.get(10001).isEmpty());
        assertEquals(1, log.get(10002).size());
    }

    @Test
    public void namesAreRecordedOnlyWhileTurnedOnAndDroppedWhenTurnedOff() {
        log.setNamesRecorded(false);
        assertTrue(log.get(10001).isEmpty());
        assertTrue(becomesActive(10001, T));
        assertTrue(log.get(10001).isEmpty());
        assertEquals(Collections.singletonList(10001), log.active(T));
    }

    @Test
    public void useWithoutANameCountsAsActivityOnly() {
        assertEquals(UsageLog.BECAME_ACTIVE | UsageLog.STORE_DUE, log.record(10001, "", T));
        assertTrue(log.get(10001).isEmpty());
        assertEquals(Collections.singletonList(10001), log.active(T));
    }

    @Test
    public void appBecomesActiveOncePerBurst() {
        assertTrue(becomesActive(10001, T));
        assertFalse(becomesActive(10001, T + WINDOW - 1));
        // Every use starts the window again.
        assertFalse(becomesActive(10001, T + 2 * WINDOW - 2));
        assertTrue(becomesActive(10001, T + 3 * WINDOW - 2));
    }

    @Test
    public void lastUseIsStoredAtMostOncePerIntervalAndUid() {
        long hour = UsageLog.STORE_INTERVAL;
        assertTrue(storeDue(10001, T));
        assertFalse(storeDue(10001, T + hour - 1));
        assertTrue(storeDue(10002, T + hour - 1));
        assertTrue(storeDue(10001, T + hour));
        assertFalse(storeDue(10001, T + hour + 1));
        // The clock was set back.
        assertTrue(storeDue(10001, T - hour));
    }

    @Test
    public void signOfLifeIsNoUse() {
        assertTrue(log.storeDue(10001, T));
        assertFalse(log.storeDue(10001, T + 1));
        assertTrue(log.active(T + 1).isEmpty());
        assertEquals(0, log.lastUse(10001));
        // The first use is stored although the app has just attached. It counts as a sign of life as well.
        assertTrue(storeDue(10001, T + 2));
        assertFalse(log.storeDue(10001, T + 3));
    }

    @Test
    public void lastUseIsKeptUntilTheAppIsGone() {
        assertEquals(0, log.lastUse(10001));
        log.record(10001, "a", T);
        log.record(10001, "", T + 5);
        assertEquals(T + 5, log.lastUse(10001));
        log.clear(10001);
        assertEquals(T + 5, log.lastUse(10001));
        log.remove(10001);
        assertEquals(0, log.lastUse(10001));
    }

    @Test
    public void appIsActiveForTheWindowAfterItsLastUse() {
        log.record(10002, "a", T);
        log.record(10001, "a", T + 5);
        assertEquals(Arrays.asList(10001, 10002), log.active(T + WINDOW - 1));
        assertEquals(Collections.singletonList(10001), log.active(T + WINDOW));
        assertTrue(log.active(T + WINDOW + 5).isEmpty());
    }

    @Test
    public void nextCheckIsWhenTheFirstActiveAppStops() {
        assertEquals(-1, log.nextCheckDelay(T));
        log.record(10001, "a", T);
        log.record(10002, "a", T + 5);
        assertEquals(WINDOW - 1, log.nextCheckDelay(T + 1));
        assertEquals(5, log.nextCheckDelay(T + WINDOW));
        assertEquals(-1, log.nextCheckDelay(T + WINDOW + 5));
    }

    @Test
    public void clockSetBackDoesNotKeepAnAppActive() {
        log.record(10001, "a", T);
        assertTrue(log.active(T - WINDOW).isEmpty());
        assertEquals(WINDOW, log.nextCheckDelay(T - WINDOW + 1));
        assertTrue(becomesActive(10001, T - WINDOW));
    }

    @Test
    public void lastUseIsTheLatestNotedUse() {
        assertEquals(0, log.lastUse());
        log.used(100);
        log.used(250);
        assertEquals(250, log.lastUse());
    }

    @Test
    public void getReturnsACopy() {
        log.record(10001, "a", 1);
        List<UsageLog.Access> before = log.get(10001);
        log.record(10001, "a", 2);
        assertEquals(1, before.get(0).count);
    }
}
