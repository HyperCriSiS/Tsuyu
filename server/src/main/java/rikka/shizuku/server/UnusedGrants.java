package rikka.shizuku.server;

/** Decides when a grant that its app no longer uses is revoked. Times are wall clock times. */
final class UnusedGrants {

    static final long DAY = 24 * 60 * 60 * 1000L;

    /** How long the running apps have to attach to a new server before a grant can count as unused. */
    static final long GRACE = 10 * 60 * 1000L;

    /** 2025-01-01 UTC. An earlier time comes from a clock that was not set and says nothing. */
    static final long MIN_TIME = 1735689600000L;

    private UnusedGrants() {
    }

    /**
     * Only the time the server runs counts, so the time it did not is added to the last use of a grant
     * when the server starts.
     *
     * @param lastSeen when the server last wrote its config, 0 if that is not known
     * @return the last use to go on with: never earlier than before and never later than now, unless
     * the clock is behind. Without a valid time of the last run the grant starts counting now.
     */
    static long afterDowntime(long lastUsed, long lastSeen, long now) {
        if (lastUsed < MIN_TIME || now < MIN_TIME) {
            return lastUsed;
        }
        long shifted = lastSeen < MIN_TIME || lastSeen > now ? now : Math.min(now, lastUsed + (now - lastSeen));
        return Math.max(lastUsed, shifted);
    }

    /**
     * How far the wall clock was set forward since the last look, 0 for less than an hour. Such a time was never lived
     * through, so no grant counts as unused for it. A clock that was not set before says nothing.
     */
    static long clockJump(long wallBefore, long elapsedBefore, long wall, long elapsed) {
        long jump = (wall - wallBefore) - (elapsed - elapsedBefore);
        return wallBefore < MIN_TIME || jump < DAY / 24 ? 0 : jump;
    }

    static long afterJump(long lastUsed, long jump, long now) {
        return lastUsed < MIN_TIME ? lastUsed : Math.max(lastUsed, Math.min(now, lastUsed + jump));
    }

    /**
     * Each hour, because the check also finds the apps that were not running when they were removed or lost the permission.
     *
     * @return when to look again, the first time once the running apps had time to attach
     */
    static long nextCheck(long uptime) {
        return uptime < GRACE ? GRACE - uptime : DAY / 24;
    }

    /**
     * @param lastUsed when the grant was last used, 0 if that is not known yet
     * @param days     the period chosen in the manager, 0 to never revoke
     * @return whether the grant was not used for longer than the period. Never without a valid time of
     * the last use, or while the clock is behind it.
     */
    static boolean isUnused(long lastUsed, long now, int days) {
        return days > 0 && lastUsed >= MIN_TIME && now - lastUsed > days * DAY;
    }
}
