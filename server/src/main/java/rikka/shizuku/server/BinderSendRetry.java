package rikka.shizuku.server;

/** Decides how often a failed binder send to the manager app is tried again. */
public final class BinderSendRetry {

    public static final int MAX_ATTEMPTS = 5;
    public static final long DELAY_MS = 1000;

    /** After the manager APK changed, the first attempt waits until the install is over. */
    public static final long APK_CHANGE_DELAY_MS = 3000;

    private BinderSendRetry() {
    }

    /**
     * @param now          the current time
     * @param apkChangedAt when the manager APK changed, on the same clock, 0 for never
     * @return how long the first attempt has to wait, 0 for not at all
     */
    public static long firstDelay(long now, long apkChangedAt) {
        return apkChangedAt == 0 ? 0 : Math.max(0, apkChangedAt + APK_CHANGE_DELAY_MS - now);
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
