package rikka.shizuku.server;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class BlockedRequestsTest {

    @Test
    public void anAppThatKeepsAskingIsReportedOncePerInterval() {
        BlockedRequests requests = new BlockedRequests();
        assertTrue(requests.report(10001, 0));
        assertFalse(requests.report(10001, BlockedRequests.INTERVAL - 1));
        assertTrue(requests.report(10002, 1));
        assertTrue(requests.report(10001, BlockedRequests.INTERVAL));
    }

    @Test
    public void theUidsThatAreRememberedAreLimited() {
        BlockedRequests requests = new BlockedRequests();
        for (int uid = 0; uid <= BlockedRequests.MAX_UIDS; uid++) {
            assertTrue(requests.report(uid, 0));
        }
        // Forgotten with the others, so it is reported again.
        assertTrue(requests.report(0, 1));
    }
}
