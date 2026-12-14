package rikka.shizuku.server;

/** Decides how often a failed binder send to the manager app is tried again. */
public final class BinderSendRetry {

    public static final int MAX_ATTEMPTS = 5;
    public static final long DELAY_MS = 1000;

    private BinderSendRetry() {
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
