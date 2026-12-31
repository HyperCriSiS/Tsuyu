package rikka.shizuku.server;

import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class CallLimitTest {

    private static void refused(CallLimit limit, int uid) {
        assertThrows(IllegalStateException.class, () -> limit.enter(uid));
    }

    @Test
    public void oneAppCannotTakeTheCallsOfAnother() {
        CallLimit limit = new CallLimit(2, 10, 1, 20, 0);
        limit.enter(10123);
        limit.enter(10123);
        refused(limit, 10123);
        limit.enter(10124);
        limit.leave(10123);
        limit.enter(10123);
    }

    @Test
    public void appsTogetherLeaveThreadsForTheManager() {
        CallLimit limit = new CallLimit(2, 3, 1, 20, 0);
        limit.enter(10123);
        limit.enter(10123);
        limit.enter(10124);
        refused(limit, 10124);
        refused(limit, 10125);
        limit.leave(10123);
        limit.enter(10125);
    }

    @Test
    public void aCallWaitsForAnotherOneToEnd() {
        CallLimit limit = new CallLimit(1, 1, 1, 20, 10_000);
        limit.enter(10123);
        new Thread(() -> limit.leave(10123)).start();
        limit.enter(10123);
    }

    @Test
    public void onlyAFewCallsWait() throws Exception {
        CallLimit limit = new CallLimit(1, 10, 1, 20, 60_000);
        limit.enter(10123);
        Thread waiter = new Thread(() -> limit.enter(10123));
        waiter.start();
        while (waiter.getState() != Thread.State.TIMED_WAITING) Thread.sleep(1);
        long start = System.nanoTime();
        refused(limit, 10123);
        assertTrue(System.nanoTime() - start < 10_000_000_000L);
        limit.leave(10123);
        waiter.join();
    }

    @Test
    public void waitingCallsLeaveThreadsForTheManagerToo() throws Exception {
        CallLimit limit = new CallLimit(1, 10, 5, 3, 60_000);
        limit.enter(10123);
        Thread waiter = new Thread(() -> limit.enter(10123));
        waiter.start();
        while (waiter.getState() != Thread.State.TIMED_WAITING) Thread.sleep(1);
        limit.enter(10124);
        refused(limit, 10125);
        limit.leave(10124);
        limit.leave(10123);
        waiter.join();
        limit.enter(10125);
    }
}
