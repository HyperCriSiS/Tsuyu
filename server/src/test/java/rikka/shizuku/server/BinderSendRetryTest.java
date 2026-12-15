package rikka.shizuku.server;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class BinderSendRetryTest {

    @Test
    public void firstAttemptWaitsOnlyRightAfterAnApkChange() {
        assertEquals(0, BinderSendRetry.firstDelay(5000, 0));
        assertEquals(BinderSendRetry.APK_CHANGE_DELAY_MS, BinderSendRetry.firstDelay(5000, 5000));
        assertEquals(1000, BinderSendRetry.firstDelay(5000 + BinderSendRetry.APK_CHANGE_DELAY_MS - 1000, 5000));
        assertEquals(0, BinderSendRetry.firstDelay(5000 + BinderSendRetry.APK_CHANGE_DELAY_MS, 5000));
        assertEquals(0, BinderSendRetry.firstDelay(60000, 5000));
    }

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
