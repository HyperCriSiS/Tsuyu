package rikka.shizuku.server.ops;

import android.content.IContentProvider;
import android.os.Bundle;
import android.system.Os;

import java.util.Arrays;
import java.util.List;

import rikka.hidden.compat.ActivityManagerApis;
import rikka.shizuku.TsuyuConstants;
import rikka.shizuku.server.api.IContentProviderUtils;

/**
 * Writes the few settings an app may change. There is no way to write any other: the shell may change
 * settings that open the device, like the ones for debugging, accessibility and package verification.
 */
public final class SettingsShim {

    /** Animation speeds, as a number from 0 to 10. */
    private static final List<String> GLOBAL_KEYS = Arrays.asList(
            "window_animation_scale", "transition_animation_scale", "animator_duration_scale");

    private SettingsShim() {
    }

    /** The value to write as the system expects it, null if the setting or the value is not accepted. */
    public static String accepted(String namespace, String key, String value) {
        if (!TsuyuConstants.SETTING_NAMESPACE_GLOBAL.equals(namespace) || !GLOBAL_KEYS.contains(key) || value == null) {
            return null;
        }
        try {
            float scale = Float.parseFloat(value);
            return scale >= 0 && scale <= 10 ? Float.toString(scale) : null;
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /** As "settings put global". The value must come from {@link #accepted}. */
    public static void putGlobal(String key, String value, int userId) throws Exception {
        String name = "settings";
        IContentProvider provider = ActivityManagerApis.getContentProviderExternal(name, userId, null, name);
        if (provider == null) {
            throw new IllegalStateException("no settings provider");
        }
        try {
            Bundle extras = new Bundle();
            extras.putString("value", value);
            extras.putInt("_user", userId);
            IContentProviderUtils.callCompat(provider, Os.getuid() == 0 ? "root" : "com.android.shell", name, "PUT_global", key, extras);
        } finally {
            ActivityManagerApis.removeContentProviderExternal(name, null);
        }
    }
}
