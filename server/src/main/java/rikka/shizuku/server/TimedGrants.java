package rikka.shizuku.server;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Grants that end at a deadline, by UID. Kept in memory only, so they also end with the server.
 * Times are {@code SystemClock.elapsedRealtime()} values.
 */
final class TimedGrants {

    /** The timer does not count the time the device sleeps, so it looks again at least this often. */
    static final long CHECK_INTERVAL = 60 * 1000;
    private static final int MAX_SECONDS = Integer.MAX_VALUE >>> ServerConstants.TIMED_SECONDS_SHIFT;

    private final Map<Integer, Long> deadlines = new HashMap<>();

    synchronized void put(int uid, long deadline) {
        deadlines.put(uid, deadline);
    }

    synchronized void remove(int uid) {
        deadlines.remove(uid);
    }

    synchronized boolean isActive(int uid, long now) {
        Long deadline = deadlines.get(uid);
        return deadline != null && now < deadline;
    }

    /** The time the grant of the UID still lasts, 0 if there is none. */
    synchronized long remaining(int uid, long now) {
        Long deadline = deadlines.get(uid);
        return deadline == null ? 0 : Math.max(0, deadline - now);
    }

    /** The UIDs whose deadline has passed. They stay until {@link #expire} drops them. */
    synchronized List<Integer> due(long now) {
        List<Integer> res = new ArrayList<>();
        for (Map.Entry<Integer, Long> entry : deadlines.entrySet()) {
            if (now >= entry.getValue()) {
                res.add(entry.getKey());
            }
        }
        return res;
    }

    /** The delay until the timer has to look again, -1 if there is no grant left. */
    synchronized long nextCheckDelay(long now) {
        long delay = -1;
        for (long deadline : deadlines.values()) {
            long remaining = Math.max(0, Math.min(deadline - now, CHECK_INTERVAL));
            delay = delay < 0 ? remaining : Math.min(delay, remaining);
        }
        return delay;
    }

    /** What getFlagsForUid reports for a grant that still lasts for the given time. */
    static int flags(long remaining) {
        if (remaining <= 0) {
            return 0;
        }
        long seconds = (Math.min(remaining, MAX_SECONDS * 1000L) + 999) / 1000;
        return ServerConstants.FLAG_TIMED | (int) seconds << ServerConstants.TIMED_SECONDS_SHIFT;
    }

    /**
     * Drops the grant of the UID if its deadline has passed.
     *
     * @return true if a grant was dropped, so the caller has to take the access back
     */
    synchronized boolean expire(int uid, long now) {
        Long deadline = deadlines.get(uid);
        if (deadline == null || now < deadline) {
            return false;
        }
        deadlines.remove(uid);
        return true;
    }
}
