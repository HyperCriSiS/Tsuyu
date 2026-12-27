package rikka.shizuku.server;

/** Decides how often a failed binder send to the manager app is tried again. */
public final class BinderSendRetry {

    public static final int MAX_ATTEMPTS = 5;
    public static final long DELAY_MS = 1000;

    /** The system stops an app twice for an update: when the install begins and shortly after it is done. */
    public static final long UPDATE_MS = 1000;

    private BinderSendRetry() {
    }

    /**
     * @param now          the current time
     * @param firstInstall when the app was installed, on the same clock
     * @param lastUpdate   when it was updated, the same as firstInstall if never
     * @return how long to wait until the update is over, 0 for not at all
     */
    public static long updateDelay(long now, long firstInstall, long lastUpdate) {
        // Nothing stops an app that was not there before. And the clock may have been set back since.
        return lastUpdate == firstInstall || now < lastUpdate ? 0 : Math.max(0, lastUpdate + UPDATE_MS - now);
    }

    /**
     * @param attempt number of the attempt that just ran, starting at 1
     * @param success whether that attempt delivered the binder
     * @return true if another attempt should follow after {@link #DELAY_MS}
     */
    public static boolean shouldRetry(int attempt, boolean success) {
        return !success && attempt < MAX_ATTEMPTS;
    }
}
