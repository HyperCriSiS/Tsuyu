package rikka.shizuku.server;

import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;

/**
 * Runs what calls into the process of an app, which one that hangs never answers. The calls for one app run in their
 * order, those for different apps side by side, so an app that hangs holds up only itself.
 */
final class AppCalls {

    private static final Executor THREADS = Executors.newCachedThreadPool();
    /** The last call for each UID. */
    private static final Map<Integer, CompletableFuture<Void>> LAST = new ConcurrentHashMap<>();

    private AppCalls() {
    }

    static void run(int uid, Runnable call) {
        LAST.compute(uid, (key, last) -> (last == null ? CompletableFuture.<Void>completedFuture(null) : last)
                .handleAsync((result, failure) -> {
                    call.run();
                    return null;
                }, THREADS));
    }
}
