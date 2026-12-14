package rikka.shizuku.server;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * What the apps used through the server, by UID: the name of a system service or the shell, how often and
 * when. Never arguments or data. Kept in memory only and capped: the app and the name that were used
 * longest ago make room for new ones. Times are {@code System.currentTimeMillis()} values.
 */
final class UsageLog {

    static final int MAX_APPS = 64;
    static final int MAX_NAMES = 32;
    /** A name comes from the binder an app passes, so it can be anything. */
    static final int MAX_NAME_LENGTH = 100;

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

    private final Map<Integer, Map<String, Access>> apps = lru(MAX_APPS);

    private static <K, V> Map<K, V> lru(int max) {
        return new LinkedHashMap<K, V>(16, 0.75f, true) {

            @Override
            protected boolean removeEldestEntry(Map.Entry<K, V> eldest) {
                return size() > max;
            }
        };
    }

    synchronized void record(int uid, String name, long now) {
        if (name.length() > MAX_NAME_LENGTH) {
            name = name.substring(0, MAX_NAME_LENGTH);
        }
        Map<String, Access> accesses = apps.get(uid);
        if (accesses == null) {
            apps.put(uid, accesses = lru(MAX_NAMES));
        }
        Access access = accesses.get(name);
        if (access == null) {
            accesses.put(name, access = new Access(name, now));
        }
        access.last = now;
        if (access.count < Integer.MAX_VALUE) {
            access.count++;
        }
    }

    /** A copy of what the UID used. */
    synchronized List<Access> get(int uid) {
        List<Access> res = new ArrayList<>();
        Map<String, Access> accesses = apps.get(uid);
        if (accesses != null) {
            for (Access access : accesses.values()) {
                Access copy = new Access(access.name, access.first);
                copy.last = access.last;
                copy.count = access.count;
                res.add(copy);
            }
        }
        return res;
    }

    synchronized void clear(int uid) {
        apps.remove(uid);
    }

    synchronized void clear() {
        apps.clear();
    }
}
