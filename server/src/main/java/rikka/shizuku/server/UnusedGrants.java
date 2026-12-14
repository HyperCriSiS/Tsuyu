package rikka.shizuku.server;

/** Decides when a grant that its app no longer uses is revoked. Times are wall clock times. */
final class UnusedGrants {

    static final long DAY = 24 * 60 * 60 * 1000L;

    /** 2025-01-01 UTC. An earlier time comes from a clock that was not set and says nothing. */
    static final long MIN_TIME = 1735689600000L;

    private UnusedGrants() {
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
