package rikka.shizuku.server;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.List;

public class UsageLogTest {

    private final UsageLog log = new UsageLog();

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
    public void clearDropsOneUidOrAll() {
        log.record(10001, "a", 1);
        log.record(10002, "a", 1);
        log.clear(10001);
        assertTrue(log.get(10001).isEmpty());
        assertEquals(1, log.get(10002).size());
        log.clear();
        assertTrue(log.get(10002).isEmpty());
    }

    @Test
    public void getReturnsACopy() {
        log.record(10001, "a", 1);
        List<UsageLog.Access> before = log.get(10001);
        log.record(10001, "a", 2);
        assertEquals(1, before.get(0).count);
    }
}
