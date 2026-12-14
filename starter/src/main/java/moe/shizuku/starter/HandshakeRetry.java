package moe.shizuku.starter;

/**
 * Retry policy for handing the user service binder to the server:
 * five attempts, with pauses that add up to five seconds.
 */
final class HandshakeRetry {

    static final int MAX_ATTEMPTS = 5;

    private HandshakeRetry() {
    }

    /**
     * @param failedAttempts number of attempts that have failed so far, starting at 1
     * @return the pause before the next attempt, or -1 when there is none left
     */
    static long delayMillis(int failedAttempts) {
        return failedAttempts < MAX_ATTEMPTS ? failedAttempts * 500L : -1;
    }
}
