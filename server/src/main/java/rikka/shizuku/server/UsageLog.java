package rikka.shizuku.server;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * What the apps did with their access, by UID: when they last used it and, if names are recorded, what
 * they used (the name of a system service or the shell), how often and when. Never arguments or data.
 * Kept in memory only and capped: the app and the name that were used longest ago make room for new
 * ones. Times are {@code System.currentTimeMillis()} values.
 */
final class UsageLog {

    static final int MAX_APPS = 64;
    static final int MAX_NAMES = 32;
    /** A name comes from the binder an app passes, so it can be anything. */
    static final int MAX_NAME_LENGTH = 100;
    /** An app counts as using the server for this long after its last use. */
    static final long ACTIVE_WINDOW = 10 * 1000;
    /** The time of the last use of an app is stored at most this often. */
    static final long STORE_INTERVAL = 60 * 60 * 1000;

    /** Results of {@link #record}: the app was not active before. */
    static final int BECAME_ACTIVE = 1;
    /** Results of {@link #record}: it is time to store that the app used its grant. */
    static final int STORE_DUE = 1 << 1;

    static final class Access {

        final String name;
        final long first;
        long last;
        int count;

        Access(String name, long first) {
            this.name = name;
            this.first = first;
        }
    }

    private static final class App {

        long last;
        long stored;
        long useStored;
        final Map<String, Access> accesses = lru(MAX_NAMES);
    }

    private final Map<Integer, App> apps = lru(MAX_APPS);
    private boolean namesRecorded;
    private volatile long lastUse;

    /**
     * Notes that an app used the server.
     *
     * @param elapsed {@code SystemClock.elapsedRealtime()}, which no change of the clock moves
     */
    void used(long elapsed) {
        lastUse = elapsed;
    }

    /** When an app last used the server, in elapsed realtime, 0 for never. */
    long lastUse() {
        return lastUse;
    }

    private static <K, V> Map<K, V> lru(int max) {
        return new LinkedHashMap<K, V>(16, 0.75f, true) {

            @Override
            protected boolean removeEldestEntry(Map.Entry<K, V> eldest) {
                return size() > max;
            }
        };
    }

    // Also true while the clock was set back, so that an app does not look active for hours.
    private static boolean isActive(long last, long now) {
        return Math.abs(now - last) < ACTIVE_WINDOW;
    }

    /** Turning the names off drops the recorded ones. */
    synchronized void setNamesRecorded(boolean namesRecorded) {
        this.namesRecorded = namesRecorded;
        if (!namesRecorded) {
            for (App app : apps.values()) {
                app.accesses.clear();
            }
        }
    }

    private App app(int uid) {
        App app = apps.get(uid);
        if (app == null) {
            apps.put(uid, app = new App());
        }
        return app;
    }

    /**
     * For a sign of life that is no use to show, like a process that attaches.
     *
     * @return whether it is time to store that the app used its grant
     */
    synchronized boolean storeDue(int uid, long now) {
        App app = app(uid);
        if (Math.abs(now - app.stored) < STORE_INTERVAL) {
            return false;
        }
        app.stored = now;
        return true;
    }

    /**
     * @param name what was used, empty if it has no name
     * @return {@link #BECAME_ACTIVE} and {@link #STORE_DUE}, as they apply
     */
    synchronized int record(int uid, String name, long now) {
        App app = app(uid);
        int res = isActive(app.last, now) ? 0 : BECAME_ACTIVE;
        app.last = now;
        // Not the interval of the signs of life: an app attaches right before its first use.
        if (Math.abs(now - app.useStored) >= STORE_INTERVAL) {
            app.useStored = app.stored = now;
            res |= STORE_DUE;
        }
        if (namesRecorded && !name.isEmpty()) {
            if (name.length() > MAX_NAME_LENGTH) {
                name = name.substring(0, MAX_NAME_LENGTH);
            }
            Access access = app.accesses.get(name);
            if (access == null) {
                app.accesses.put(name, access = new Access(name, now));
            }
            access.last = now;
            if (access.count < Integer.MAX_VALUE) {
                access.count++;
            }
        }
        return res;
    }

    /** When the UID last used its access, 0 if it did not since the server started. */
    synchronized long lastUse(int uid) {
        App app = apps.get(uid);
        return app == null ? 0 : app.last;
    }

    /** For an app that is gone: a new one can get its UID. */
    synchronized void remove(int uid) {
        apps.remove(uid);
    }

    /** The UIDs that are active, in ascending order. */
    synchronized List<Integer> active(long now) {
        List<Integer> res = new ArrayList<>();
        for (Map.Entry<Integer, App> entry : apps.entrySet()) {
            if (isActive(entry.getValue().last, now)) {
                res.add(entry.getKey());
            }
        }
        Collections.sort(res);
        return res;
    }

    /** The delay until the first active app stops being active, -1 if none is active. */
    synchronized long nextCheckDelay(long now) {
        long delay = -1;
        for (App app : apps.values()) {
            if (isActive(app.last, now)) {
                long remaining = Math.min(ACTIVE_WINDOW, app.last + ACTIVE_WINDOW - now);
                delay = delay < 0 ? remaining : Math.min(delay, remaining);
            }
        }
        return delay;
    }

    /** A copy of what the UID used. */
    synchronized List<Access> get(int uid) {
        List<Access> res = new ArrayList<>();
        App app = apps.get(uid);
        if (app != null) {
            for (Access access : app.accesses.values()) {
                Access copy = new Access(access.name, access.first);
                copy.last = access.last;
                copy.count = access.count;
                res.add(copy);
            }
        }
        return res;
    }

    synchronized void clear(int uid) {
        App app = apps.get(uid);
        if (app != null) {
            app.accesses.clear();
        }
    }
}
