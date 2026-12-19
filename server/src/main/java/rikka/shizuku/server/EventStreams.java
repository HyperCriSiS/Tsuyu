package rikka.shizuku.server;

import static rikka.shizuku.TsuyuConstants.EVENT_APP_OPS;
import static rikka.shizuku.TsuyuConstants.EVENT_PACKAGES;
import static rikka.shizuku.TsuyuConstants.RESULT_FAILED;
import static rikka.shizuku.TsuyuConstants.RESULT_INVALID;
import static rikka.shizuku.TsuyuConstants.RESULT_OK;
import static rikka.shizuku.TsuyuConstants.RESULT_UNSUPPORTED;

import android.content.Intent;
import android.os.Binder;
import android.os.Bundle;
import android.os.IBinder;
import android.os.Parcel;
import android.os.RemoteException;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import moe.shizuku.server.ITsuyuEventListener;
import rikka.shizuku.TsuyuConstants;
import rikka.shizuku.server.ops.AppOpsShim;
import rikka.shizuku.server.ops.HiddenMethod;
import rikka.shizuku.server.ops.PackageShim;
import rikka.shizuku.server.util.Logger;
import rikka.shizuku.server.util.UserHandleCompat;

/**
 * Changes on the device that apps can listen to instead of asking again and again. The server watches
 * each stream with one observer at the system, while the stream has a listener, and passes the events on
 * one-way. A listener ends with its process, with the grant of its app, and when it does not take the
 * events in time.
 */
class EventStreams {

    private static final Logger LOGGER = new Logger("EventStreams");

    /** More than an app needs, and few enough that an app can't fill the memory of the server. */
    static final int MAX_LISTENERS_PER_UID = 8;

    private final class Listener implements IBinder.DeathRecipient {

        final int stream;
        final int uid;
        final ITsuyuEventListener listener;

        Listener(int stream, int uid, ITsuyuEventListener listener) {
            this.stream = stream;
            this.uid = uid;
            this.listener = listener;
        }

        @Override
        public void binderDied() {
            remove(stream, listener.asBinder());
        }
    }

    /** Whether the app of the UID may get the events of the stream right now. */
    interface Grants {

        boolean mayListen(int uid, int stream);
    }

    private final Grants grants;
    private final List<Listener> listeners = new ArrayList<>();
    private final Set<Integer> watched = new HashSet<>();
    /** What {@link #watch} gave the system, by stream. */
    private final Map<Integer, Object> callbacks = new HashMap<>();

    EventStreams(Grants grants) {
        this.grants = grants;
    }

    /** @return a RESULT value */
    synchronized int add(int stream, int uid, ITsuyuEventListener listener) {
        if (listener == null || (stream != EVENT_PACKAGES && stream != EVENT_APP_OPS)) {
            return RESULT_INVALID;
        }
        int count = 0;
        for (Listener l : listeners) {
            if (l.stream == stream && l.listener.asBinder() == listener.asBinder()) {
                return RESULT_OK;
            }
            count += l.uid == uid ? 1 : 0;
        }
        // Asked again under the lock that removeUid takes: the grant may have ended since the caller was checked.
        if (count >= MAX_LISTENERS_PER_UID || !grants.mayListen(uid, stream)) {
            return RESULT_FAILED;
        }
        if (!watched.contains(stream)) {
            if (!watch(stream)) {
                return RESULT_UNSUPPORTED;
            }
            watched.add(stream);
        }
        Listener l = new Listener(stream, uid, listener);
        try {
            listener.asBinder().linkToDeath(l, 0);
        } catch (RemoteException e) {
            unwatchUnused();
            return RESULT_FAILED;
        }
        listeners.add(l);
        return RESULT_OK;
    }

    synchronized void remove(int stream, IBinder listener) {
        removeIf(l -> l.stream == stream && l.listener.asBinder() == listener);
    }

    /** For an app that lost its grant. */
    synchronized void removeUid(int uid) {
        removeIf(l -> l.uid == uid);
    }

    private interface Filter {

        boolean matches(Listener l);
    }

    private void removeIf(Filter filter) {
        for (Listener l : new ArrayList<>(listeners)) {
            if (filter.matches(l)) {
                listeners.remove(l);
                try {
                    l.listener.asBinder().unlinkToDeath(l, 0);
                } catch (Throwable ignored) {
                    // Already dead.
                }
            }
        }
        unwatchUnused();
    }

    /** A stream without a listener costs the system work for nothing. One that can't be ended stays watched. */
    private void unwatchUnused() {
        for (int stream : new ArrayList<>(watched)) {
            boolean used = false;
            for (Listener l : listeners) {
                used |= l.stream == stream;
            }
            if (!used && unwatch(stream)) {
                watched.remove(stream);
            }
        }
    }

    /**
     * The user an event belongs to: that of the UID it is about, else the one the system sent it for.
     * Negative if neither is known.
     */
    static int userOf(int uid, int userHandle) {
        return uid >= 0 ? UserHandleCompat.getUserId(uid) : userHandle;
    }

    /** @param userId the user the event belongs to. Only its listeners get the event, none if it is negative. */
    void dispatch(int stream, int userId, Bundle event) {
        List<Listener> current;
        synchronized (this) {
            current = new ArrayList<>(listeners);
        }
        for (Listener l : current) {
            if (l.stream != stream || userId != UserHandleCompat.getUserId(l.uid)) {
                continue;
            }
            try {
                // A timed grant can be over before the server takes it back.
                if (!grants.mayListen(l.uid, stream)) {
                    throw new SecurityException();
                }
                l.listener.onEvent(stream, event);
            } catch (Throwable tr) {
                // No grant, dead, or it does not take its events and the buffer for them is full.
                remove(stream, l.listener.asBinder());
            }
        }
    }

    /** Whether the device has the stream. Asks no service. */
    static boolean isSupported(int stream) {
        return stream == EVENT_PACKAGES ? PackageShim.WATCH.isSupported()
                : stream == EVENT_APP_OPS && AppOpsShim.WATCH_MODE.isSupported();
    }

    /** Ends what {@link #watch} started. */
    boolean unwatch(int stream) {
        try {
            (stream == EVENT_PACKAGES ? PackageShim.UNWATCH : AppOpsShim.STOP_WATCHING_MODE).call(callbacks.get(stream));
            callbacks.remove(stream);
            return true;
        } catch (Throwable tr) {
            LOGGER.w(tr, "can't end the watch of stream %d", stream);
            return false;
        }
    }

    /** Starts to watch the stream at the system. Called only for a stream that is not watched. */
    boolean watch(int stream) {
        try {
            if (stream == EVENT_PACKAGES) {
                String type = "android.os.IRemoteCallback";
                Object callback = HiddenMethod.asInterface(type, new Callback(type) {

                    @Override
                    void onCall(Parcel data) {
                        Bundle result = data.readInt() != 0 ? Bundle.CREATOR.createFromParcel(data) : null;
                        if (result == null) {
                            return;
                        }
                        // The system wraps the broadcast it would send. The key is no public constant.
                        for (String key : result.keySet()) {
                            Object value = result.get(key);
                            if (value instanceof Intent) {
                                Intent intent = (Intent) value;
                                // An event for several packages names no UID. Intent.EXTRA_USER_HANDLE is hidden.
                                dispatch(EVENT_PACKAGES, userOf(intent.getIntExtra(Intent.EXTRA_UID, -1),
                                        intent.getIntExtra("android.intent.extra.user_handle", -1)), packageEvent(intent));
                            }
                        }
                    }
                });
                PackageShim.WATCH.call(callback, -1);
                callbacks.put(stream, callback);
            } else {
                String type = "com.android.internal.app.IAppOpsCallback";
                Object callback = HiddenMethod.asInterface(type, new Callback(type) {

                    @Override
                    void onCall(Parcel data) throws Exception {
                        // Later versions send more, which is not needed.
                        int code = data.readInt();
                        int uid = data.readInt();
                        Bundle event = new Bundle();
                        event.putString(TsuyuConstants.EVENT_OP, AppOpsShim.name(code));
                        event.putInt(TsuyuConstants.EVENT_UID, uid);
                        event.putString(TsuyuConstants.EVENT_PACKAGE, data.readString());
                        dispatch(EVENT_APP_OPS, userOf(uid, -1), event);
                    }
                });
                // There is no way to watch all ops at once. Once one is watched there is no trying again,
                // which would report its changes twice.
                boolean any = false;
                for (int code = AppOpsShim.count() - 1; code >= 0; code--) {
                    try {
                        AppOpsShim.WATCH_MODE.call(code, null, callback);
                        any = true;
                    } catch (Exception e) {
                        if (!any) {
                            throw e;
                        }
                    }
                }
                callbacks.put(stream, callback);
            }
            return true;
        } catch (Throwable tr) {
            LOGGER.w(tr, "can't watch stream %d", stream);
            return false;
        }
    }

    private static Bundle packageEvent(Intent intent) {
        Bundle event = new Bundle();
        event.putString(TsuyuConstants.EVENT_ACTION, intent.getAction());
        if (intent.getData() != null) {
            event.putString(TsuyuConstants.EVENT_PACKAGE, intent.getData().getSchemeSpecificPart());
        }
        event.putStringArray(TsuyuConstants.EVENT_PACKAGES_LIST, intent.getStringArrayExtra(Intent.EXTRA_CHANGED_PACKAGE_LIST));
        event.putInt(TsuyuConstants.EVENT_UID, intent.getIntExtra(Intent.EXTRA_UID, -1));
        event.putBoolean(TsuyuConstants.EVENT_REPLACING, intent.getBooleanExtra(Intent.EXTRA_REPLACING, false));
        return event;
    }

    /**
     * The receiving end of a one-way callback interface of the system with a single method. Read by hand:
     * the interfaces are hidden, and of their arguments only the first ones are needed.
     */
    private abstract static class Callback extends Binder {

        private final String descriptor;

        Callback(String descriptor) {
            this.descriptor = descriptor;
            attachInterface(null, descriptor);
        }

        abstract void onCall(Parcel data) throws Exception;

        @Override
        protected boolean onTransact(int code, Parcel data, Parcel reply, int flags) throws RemoteException {
            if (code != FIRST_CALL_TRANSACTION) {
                return super.onTransact(code, data, reply, flags);
            }
            // Only the system got this binder. Checked anyway, since what arrives here goes to apps.
            if (UserHandleCompat.getAppId(Binder.getCallingUid()) != 1000) {
                return false;
            }
            try {
                data.enforceInterface(descriptor);
                onCall(data);
            } catch (Throwable tr) {
                LOGGER.w(tr, descriptor);
            }
            return true;
        }
    }
}
