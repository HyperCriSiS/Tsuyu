package rikka.shizuku.server;

import java.util.HashMap;
import java.util.Map;

/** Which blocked requests the log of the manager gets: an app that keeps asking is noted once per interval. */
final class BlockedRequests {

    static final long INTERVAL = 60 * 1000;
    static final int MAX_UIDS = 100;

    private final Map<Integer, Long> reported = new HashMap<>();

    /** @param now elapsed time */
    synchronized boolean report(int uid, long now) {
        Long last = reported.get(uid);
        if (last != null && now - last < INTERVAL) {
            return false;
        }
        if (reported.size() >= MAX_UIDS) {
            reported.clear();
        }
        reported.put(uid, now);
        return true;
    }
}
