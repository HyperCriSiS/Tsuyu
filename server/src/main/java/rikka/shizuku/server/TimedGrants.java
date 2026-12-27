package rikka.shizuku.server;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.IntPredicate;

/**
 * Grants that end at a deadline, by UID. Times are {@code SystemClock.elapsedRealtime()} values. The
 * store keeps them for a restart of the server within the same boot.
 */
final class TimedGrants {

    /** Where the grants are kept for the next start of the server. */
    interface Store {

        void putTimed(int uid, long deadline);

        void removeTimed(int uid);
    }

    /** The timer does not count the time the device sleeps, so it looks again at least this often. */
    static final long CHECK_INTERVAL = 60 * 1000;
    private static final int MAX_SECONDS = Integer.MAX_VALUE >>> ServerConstants.TIMED_SECONDS_SHIFT;

    private final Map<Integer, Long> deadlines = new HashMap<>();
    private final Store store;

    /** @param restored the grants the last server left, as {@link #restoredDeadline} let them continue */
    TimedGrants(Store store, Map<Integer, Long> restored) {
        this.store = store;
        deadlines.putAll(restored);
    }

    /**
     * The deadline a stored grant continues with after a restart of the server, 0 if it does not continue.
     * Times since boot mean nothing after a reboot, so the grant must be from this boot, and it ends at
     * the earlier of both clocks: never later than it was given for, whatever happened to the wall clock.
     *
     * @param storedBoot the boot id stored with the grant, null if there was none
     * @param boot       the boot id now, null if it can't be read
     */
    static long restoredDeadline(String storedBoot, String boot, long elapsedDeadline, long wallDeadline, long nowElapsed, long nowWall) {
        if (boot == null || boot.isEmpty() || !boot.equals(storedBoot)) {
            return 0;
        }
        long remaining = Math.min(elapsedDeadline - nowElapsed, wallDeadline - nowWall);
        return remaining > 0 ? nowElapsed + remaining : 0;
    }

    synchronized void put(int uid, long deadline) {
        deadlines.put(uid, deadline);
        store.putTimed(uid, deadline);
    }

    synchronized void remove(int uid) {
        if (deadlines.remove(uid) != null) {
            store.removeTimed(uid);
        }
    }

    /**
     * Drops the grants of apps that are gone and returns their UIDs. In a profile an app gets the same UID when it is
     * installed again, but it is a new one then.
     */
    List<Integer> dropGone(IntPredicate gone) {
        List<Integer> uids;
        synchronized (this) {
            uids = new ArrayList<>(deadlines.keySet());
        }
        // Without the lock: this asks the system, and every call of an app needs the lock.
        uids.removeIf(uid -> !gone.test(uid));
        uids.forEach(this::remove);
        return uids;
    }

    synchronized boolean isActive(int uid, long now) {
        Long deadline = deadlines.get(uid);
        return deadline != null && now < deadline;
    }

    /** Whether the UID has a grant whose deadline has passed and that {@link #expire} has not dropped yet. */
    synchronized boolean isOver(int uid, long now) {
        Long deadline = deadlines.get(uid);
        return deadline != null && now >= deadline;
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
        store.removeTimed(uid);
        return true;
    }
}
