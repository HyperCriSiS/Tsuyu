package rikka.shizuku.server;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.ArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

public class AppCallsTest {

    private static final int UID = 10123;

    private static void await(CountDownLatch latch) {
        try {
            assertTrue(latch.await(5, TimeUnit.SECONDS));
        } catch (InterruptedException e) {
            throw new AssertionError(e);
        }
    }

    @Test
    public void anAppThatHangsHoldsUpOnlyItself() {
        CountDownLatch answers = new CountDownLatch(1);
        CountDownLatch other = new CountDownLatch(1);
        CountDownLatch over = new CountDownLatch(1);
        List<String> calls = Collections.synchronizedList(new ArrayList<>());
        AppCalls.run(UID, () -> {
            await(answers);
            calls.add("first");
        });
        AppCalls.run(UID, () -> {
            calls.add("second");
            over.countDown();
        });
        AppCalls.run(UID + 1, other::countDown);
        await(other);
        assertEquals(Collections.emptyList(), calls);
        answers.countDown();
        await(over);
        assertEquals(Arrays.asList("first", "second"), calls);
    }

    @Test(timeout = 5000)
    public void theWaitForAnAppThatHangsEnds() {
        CountDownLatch answers = new CountDownLatch(1);
        List<String> calls = Collections.synchronizedList(new ArrayList<>());
        AppCalls.runAndWait(UID + 2, 100, () -> await(answers));
        assertEquals(1, answers.getCount());
        answers.countDown();
        AppCalls.runAndWait(UID + 2, 4000, () -> calls.add("told"));
        assertEquals(Collections.singletonList("told"), calls);
    }

    @Test
    public void aCallThatFailsKeepsNoLaterOneFromRunning() {
        CountDownLatch over = new CountDownLatch(1);
        AppCalls.run(UID, () -> {
            throw new IllegalStateException();
        });
        AppCalls.run(UID, over::countDown);
        await(over);
    }
}
