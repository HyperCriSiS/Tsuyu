package rikka.shizuku.server.ops;

import android.os.IBinder;

import androidx.annotation.Nullable;

import rikka.hidden.compat.ActivityManagerApis;

/** Gives a content provider back that the server got with getContentProviderExternal. */
public final class ProviderShim {

    /** From Android 10 on. */
    private static final HiddenMethod REMOVE = new HiddenMethod("activity", "android.app.IActivityManager",
            "removeContentProviderExternalAsUser", "String,IBinder,int");

    private ProviderShim() {
    }

    /**
     * The older call knows only the user of the server. For an app of another user Android never counted the provider as
     * given back, and kept the app in the rank of one on the screen until it ended.
     */
    public static void remove(String name, @Nullable IBinder token, int userId) throws Exception {
        if (REMOVE.isSupported()) {
            REMOVE.call(name, token, userId);
        } else {
            ActivityManagerApis.removeContentProviderExternal(name, token);
        }
    }
}
