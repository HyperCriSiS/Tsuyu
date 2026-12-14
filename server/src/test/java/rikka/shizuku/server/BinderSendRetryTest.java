package rikka.shizuku.server;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class BinderSendRetryTest {

    @Test
    public void successNeverRetries() {
        assertFalse(BinderSendRetry.shouldRetry(1, true));
        assertFalse(BinderSendRetry.shouldRetry(BinderSendRetry.MAX_ATTEMPTS - 1, true));
    }

    @Test
    public void failureRetriesUntilTheLastAttempt() {
        for (int attempt = 1; attempt < BinderSendRetry.MAX_ATTEMPTS; attempt++) {
            assertTrue(BinderSendRetry.shouldRetry(attempt, false));
        }
    }

    @Test
    public void failureOnTheLastAttemptGivesUp() {
        assertFalse(BinderSendRetry.shouldRetry(BinderSendRetry.MAX_ATTEMPTS, false));
        assertFalse(BinderSendRetry.shouldRetry(BinderSendRetry.MAX_ATTEMPTS + 1, false));
    }
}
