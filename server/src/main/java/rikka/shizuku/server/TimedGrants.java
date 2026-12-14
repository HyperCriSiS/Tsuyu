package rikka.shizuku.server;

import java.util.HashMap;
import java.util.Map;

/**
 * Grants that end at a deadline, by UID. Kept in memory only, so they also end with the server.
 * Times are {@code SystemClock.elapsedRealtime()} values.
 */
final class TimedGrants {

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
