package rikka.shizuku.server;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class BinderSendRetryTest {

    @Test
    public void callsWaitOnlyRightAfterAnUpdate() {
        assertEquals(BinderSendRetry.UPDATE_MS, BinderSendRetry.updateDelay(5000, 10, 5000));
        assertEquals(100, BinderSendRetry.updateDelay(5000 + BinderSendRetry.UPDATE_MS - 100, 10, 5000));
        assertEquals(0, BinderSendRetry.updateDelay(5000 + BinderSendRetry.UPDATE_MS, 10, 5000));
        assertEquals(0, BinderSendRetry.updateDelay(60000, 10, 5000));
    }

    @Test
    public void aNewAppGetsItsBinderAtOnce() {
        assertEquals(0, BinderSendRetry.updateDelay(5000, 5000, 5000));
    }

    @Test
    public void aClockThatWasSetBackHoldsNothingUp() {
        assertEquals(0, BinderSendRetry.updateDelay(5000, 10, 60000));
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
