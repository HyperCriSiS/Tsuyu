package rikka.shizuku.server;

import static org.junit.Assert.assertEquals;
import static rikka.shizuku.TsuyuConstants.EVENT_APP_OPS;
import static rikka.shizuku.TsuyuConstants.EVENT_PACKAGES;
import static rikka.shizuku.TsuyuConstants.RESULT_FAILED;
import static rikka.shizuku.TsuyuConstants.RESULT_INVALID;
import static rikka.shizuku.TsuyuConstants.RESULT_OK;
import static rikka.shizuku.TsuyuConstants.RESULT_UNSUPPORTED;

import android.os.Bundle;
import android.os.IBinder;
import android.os.RemoteException;

import org.junit.Test;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import moe.shizuku.server.ITsuyuEventListener;

public class EventStreamsTest {

    /** A listener in another process, as far as the streams can tell. */
    private static final class Client implements ITsuyuEventListener {

        final List<Integer> events = new ArrayList<>();
        final List<IBinder.DeathRecipient> deathRecipients = new ArrayList<>();
        boolean full;
        private final IBinder binder = (IBinder) Proxy.newProxyInstance(IBinder.class.getClassLoader(),
                new Class<?>[]{IBinder.class}, (proxy, method, args) -> {
                    switch (method.getName()) {
                        case "linkToDeath":
                            deathRecipients.add((IBinder.DeathRecipient) args[0]);
                            return null;
                        case "unlinkToDeath":
                            return deathRecipients.remove(args[0]);
                        case "equals":
                            return proxy == args[0];
                        case "hashCode":
                            return System.identityHashCode(proxy);
                        default:
                            return null;
                    }
                });

        @Override
        public void onEvent(int stream, Bundle event) throws RemoteException {
            if (full) {
                throw new RemoteException();
            }
            events.add(stream);
        }

        @Override
        public IBinder asBinder() {
            return binder;
        }
    }

    private int watches;
    private int unwatches;
    private boolean canUnwatch = true;
    private boolean supported = true;
    private final Set<Integer> noGrant = new HashSet<>();
    private final EventStreams streams = new EventStreams((uid, stream) -> !noGrant.contains(uid)) {

        @Override
        boolean watch(int stream) {
            watches++;
            return supported;
        }

        @Override
        boolean unwatch(int stream) {
            unwatches++;
            return canUnwatch;
        }
    };

    @Test
    public void eachStreamIsWatchedOnceAndGoesToItsListenersOnly() {
        Client a = new Client();
        Client b = new Client();
        assertEquals(RESULT_OK, streams.add(EVENT_PACKAGES, 10001, a));
        assertEquals(RESULT_OK, streams.add(EVENT_PACKAGES, 10002, b));
        assertEquals(RESULT_OK, streams.add(EVENT_APP_OPS, 10002, b));
        // Adding a listener again changes nothing.
        assertEquals(RESULT_OK, streams.add(EVENT_PACKAGES, 10001, a));
        assertEquals(2, watches);
        streams.dispatch(EVENT_PACKAGES, 0, null);
        streams.dispatch(EVENT_APP_OPS, 0, null);
        assertEquals(1, a.events.size());
        assertEquals(2, b.events.size());
    }

    @Test
    public void unknownOrUnsupportedStreamTakesNoListener() {
        Client a = new Client();
        assertEquals(RESULT_INVALID, streams.add(99, 10001, a));
        assertEquals(RESULT_INVALID, streams.add(EVENT_PACKAGES, 10001, null));
        supported = false;
        assertEquals(RESULT_UNSUPPORTED, streams.add(EVENT_PACKAGES, 10001, a));
        // The next listener tries again.
        supported = true;
        assertEquals(RESULT_OK, streams.add(EVENT_PACKAGES, 10001, a));
        assertEquals(2, watches);
    }

    @Test
    public void listenerEndsWithItsProcessItsGrantAndWhenItIsRemoved() {
        Client dies = new Client();
        Client revoked = new Client();
        Client removed = new Client();
        Client stays = new Client();
        streams.add(EVENT_PACKAGES, 10001, dies);
        streams.add(EVENT_PACKAGES, 10002, revoked);
        streams.add(EVENT_PACKAGES, 10003, removed);
        streams.add(EVENT_PACKAGES, 10004, stays);
        dies.deathRecipients.get(0).binderDied();
        streams.removeUid(10002);
        streams.remove(EVENT_PACKAGES, removed.asBinder());
        // Another stream of the same listener is not meant.
        streams.remove(EVENT_APP_OPS, stays.asBinder());
        streams.dispatch(EVENT_PACKAGES, 0, null);
        assertEquals(0, dies.events.size() + revoked.events.size() + removed.events.size());
        assertEquals(1, stays.events.size());
        assertEquals(0, revoked.deathRecipients.size() + removed.deathRecipients.size());
    }

    @Test
    public void appWithoutGrantNeitherAddsAListenerNorGetsEvents() {
        Client late = new Client();
        Client expired = new Client();
        Client stays = new Client();
        // The grant ended between the check of the caller and the add.
        noGrant.add(10001);
        assertEquals(RESULT_FAILED, streams.add(EVENT_PACKAGES, 10001, late));
        streams.add(EVENT_PACKAGES, 10002, expired);
        streams.add(EVENT_PACKAGES, 10003, stays);
        // The grant ended and the server has not taken it back yet.
        noGrant.add(10002);
        streams.dispatch(EVENT_PACKAGES, 0, null);
        noGrant.clear();
        streams.dispatch(EVENT_PACKAGES, 0, null);
        assertEquals(0, late.events.size() + expired.events.size());
        assertEquals(0, late.deathRecipients.size() + expired.deathRecipients.size());
        assertEquals(2, stays.events.size());
    }

    @Test
    public void eventOfAnAppGoesToTheListenersOfItsUserOnly() {
        Client owner = new Client();
        Client profile = new Client();
        streams.add(EVENT_PACKAGES, 10001, owner);
        streams.add(EVENT_PACKAGES, 1010001, profile);
        streams.dispatch(EVENT_PACKAGES, EventStreams.userOf(10123, -1), null);
        assertEquals(1, owner.events.size());
        assertEquals(0, profile.events.size());
        // The UID counts, whatever user the system names next to it.
        streams.dispatch(EVENT_PACKAGES, EventStreams.userOf(1010123, 0), null);
        assertEquals(1, owner.events.size());
        assertEquals(1, profile.events.size());
        // An event for several packages has no UID, only the user it was sent for.
        streams.dispatch(EVENT_PACKAGES, EventStreams.userOf(-1, 10), null);
        assertEquals(1, owner.events.size());
        assertEquals(2, profile.events.size());
        // An event of an unknown user goes to nobody.
        streams.dispatch(EVENT_PACKAGES, EventStreams.userOf(-1, -1), null);
        assertEquals(3, owner.events.size() + profile.events.size());
    }

    @Test
    public void streamIsWatchedOnlyWhileItHasAListener() {
        Client a = new Client();
        Client b = new Client();
        streams.add(EVENT_APP_OPS, 10001, a);
        streams.add(EVENT_APP_OPS, 10002, b);
        streams.add(EVENT_PACKAGES, 10002, b);
        streams.remove(EVENT_APP_OPS, a.asBinder());
        assertEquals(0, unwatches);
        streams.removeUid(10002);
        assertEquals(2, unwatches);
        // The next listener starts the watch again.
        streams.add(EVENT_APP_OPS, 10001, a);
        assertEquals(3, watches);
        // A watch that can't be ended is not started a second time, which would report every change twice.
        canUnwatch = false;
        streams.remove(EVENT_APP_OPS, a.asBinder());
        streams.add(EVENT_APP_OPS, 10001, a);
        assertEquals(3, watches);
        // A listener that is refused leaves no watch behind.
        noGrant.add(10003);
        streams.add(EVENT_PACKAGES, 10003, new Client());
        assertEquals(3, watches);
    }

    @Test
    public void listenerThatDoesNotTakeItsEventsIsDropped() {
        Client slow = new Client();
        Client other = new Client();
        streams.add(EVENT_PACKAGES, 10001, slow);
        streams.add(EVENT_PACKAGES, 10002, other);
        slow.full = true;
        streams.dispatch(EVENT_PACKAGES, 0, null);
        slow.full = false;
        streams.dispatch(EVENT_PACKAGES, 0, null);
        assertEquals(0, slow.events.size());
        assertEquals(2, other.events.size());
    }

    @Test
    public void anAppCanNotAddListenersWithoutEnd() {
        for (int i = 0; i < EventStreams.MAX_LISTENERS_PER_UID; i++) {
            assertEquals(RESULT_OK, streams.add(EVENT_PACKAGES, 10001, new Client()));
        }
        assertEquals(RESULT_FAILED, streams.add(EVENT_PACKAGES, 10001, new Client()));
        assertEquals(RESULT_OK, streams.add(EVENT_PACKAGES, 10002, new Client()));
    }
}
