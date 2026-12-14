package moe.shizuku.starter;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

public class HandshakeRetryTest {

    @Test
    public void pausesGrowAndAddUpToFiveSeconds() {
        long total = 0;
        long previous = 0;
        for (int failed = 1; failed < HandshakeRetry.MAX_ATTEMPTS; failed++) {
            long delay = HandshakeRetry.delayMillis(failed);
            assertEquals(true, delay > previous);
            previous = delay;
            total += delay;
        }
        assertEquals(5000, total);
    }

    @Test
    public void givesUpAfterTheLastAttempt() {
        assertEquals(-1, HandshakeRetry.delayMillis(HandshakeRetry.MAX_ATTEMPTS));
        assertEquals(-1, HandshakeRetry.delayMillis(HandshakeRetry.MAX_ATTEMPTS + 1));
    }
}
