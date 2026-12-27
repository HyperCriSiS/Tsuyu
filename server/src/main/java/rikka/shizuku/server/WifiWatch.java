package rikka.shizuku.server;

import static rikka.shizuku.server.ServerConstants.USAGE_OPTION_WATCH_WIFI;

import android.annotation.SuppressLint;
import android.content.Context;
import android.content.ContextWrapper;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkRequest;
import android.os.Process;

import androidx.annotation.Keep;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;

import rikka.shizuku.server.util.Logger;

/** Tells the manager when the device joins a Wi-Fi network. Android may freeze or end the manager in the background, but not the server. */
final class WifiWatch {

    private static final Logger LOGGER = new Logger("WifiWatch");

    private final Runnable onJoined;
    private ConnectivityManager manager;
    private ConnectivityManager.NetworkCallback callback;

    WifiWatch(Runnable onJoined) {
        this.onJoined = onJoined;
    }

    /** Main thread only. A new watch reports the network the device is on right away. */
    @SuppressLint("MissingPermission") // The shell and root have it.
    void update(int usageOptions) {
        boolean watch = (usageOptions & USAGE_OPTION_WATCH_WIFI) != 0;
        if (watch == (callback != null)) {
            return;
        }
        try {
            if (watch) {
                ConnectivityManager.NetworkCallback added = new ConnectivityManager.NetworkCallback() {
                    @Override
                    public void onAvailable(Network network) {
                        onJoined.run();
                    }
                };
                if (manager == null) {
                    manager = connectivityManager();
                }
                // Also a network without internet.
                manager.registerNetworkCallback(new NetworkRequest.Builder()
                        .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                        .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                        .removeCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
                        .build(), added);
                callback = added;
            } else {
                ConnectivityManager.NetworkCallback removed = callback;
                callback = null;
                manager.unregisterNetworkCallback(removed);
            }
        } catch (Throwable tr) {
            // The manager still notices it itself while it runs.
            LOGGER.w(tr, "can't watch Wi-Fi");
        }
    }

    /** The server is no app and has no context. Android checks that the package of the context belongs to the caller. */
    @SuppressLint({"PrivateApi", "DiscouragedPrivateApi", "SoonBlockedPrivateApi"})
    private static ConnectivityManager connectivityManager() throws ReflectiveOperationException {
        Class<?> type = Class.forName("android.app.ActivityThread");
        Constructor<?> constructor = type.getDeclaredConstructor();
        constructor.setAccessible(true);
        Context system = (Context) type.getMethod("getSystemContext").invoke(constructor.newInstance());
        String name = Process.myUid() == 0 ? "root" : "com.android.shell";
        ConnectivityManager manager = system.getSystemService(ConnectivityManager.class);
        Field context = ConnectivityManager.class.getDeclaredField("mContext");
        context.setAccessible(true);
        context.set(manager, new ContextWrapper(system) {
            @Override
            public String getPackageName() {
                return name;
            }

            // Hidden in the SDK, so nothing else tells R8 that it is called.
            @Keep
            public String getOpPackageName() {
                return name;
            }

            @Override
            public String getAttributionTag() {
                return null;
            }
        });
        return manager;
    }
}
