package moe.shizuku.manager.app;

import android.content.Context;
import android.content.res.ColorStateList;
import android.os.Build;
import android.util.TypedValue;
import android.view.View;
import androidx.annotation.StyleRes;
import androidx.core.graphics.ColorUtils;
import com.google.android.material.snackbar.Snackbar;
import moe.shizuku.manager.R;
import moe.shizuku.manager.ShizukuSettings;
import moe.shizuku.manager.utils.EnvironmentUtils;
import rikka.core.util.ResourceUtils;

public class ThemeHelper {

    private static final String THEME_DEFAULT = "DEFAULT";
    private static final String THEME_BLACK = "BLACK";

    public static final String GOLD_STYLE_BALANCED = "balanced";
    public static final String GOLD_STYLE_RICH = "rich";
    public static final String GOLD_STYLE_QUIET = "quiet";

    public static boolean isBlackNightTheme(Context context) {
        return ShizukuSettings.getPreferences().getBoolean(ShizukuSettings.Keys.KEY_BLACK_NIGHT_THEME, EnvironmentUtils.isWatch());
    }

    public static boolean isUsingSystemColor() {
        return Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
                && ShizukuSettings.getPreferences().getBoolean(ShizukuSettings.Keys.KEY_USE_SYSTEM_COLOR, false);
    }

    public static String getGoldStyle() {
        return ShizukuSettings.getPreferences().getString(ShizukuSettings.Keys.KEY_GOLD_STYLE, GOLD_STYLE_BALANCED);
    }

    private static String getSurfaceTheme(Context context) {
        if (isBlackNightTheme(context)
                && ResourceUtils.isNightMode(context.getResources().getConfiguration()))
            return THEME_BLACK;

        return ShizukuSettings.getPreferences().getString(ShizukuSettings.Keys.KEY_LIGHT_THEME, THEME_DEFAULT);
    }

    // The gold style is part of the key, so activities recreate when it changes.
    public static String getTheme(Context context) {
        return getSurfaceTheme(context) + "_" + getGoldStyle();
    }

    @StyleRes
    public static int getThemeStyleRes(Context context) {
        switch (getSurfaceTheme(context)) {
            case THEME_BLACK:
                return R.style.ThemeOverlay_Black;
            case THEME_DEFAULT:
            default:
                return R.style.ThemeOverlay;
        }
    }

    /** The overlay of the gold style, 0 for Balanced, which the base themes are, and with system colors. */
    @StyleRes
    public static int getGoldStyleRes() {
        if (isUsingSystemColor()) return 0;
        switch (getGoldStyle()) {
            case GOLD_STYLE_RICH:
                return R.style.ThemeOverlay_Gold_Rich;
            case GOLD_STYLE_QUIET:
                return R.style.ThemeOverlay_Gold_Quiet;
            default:
                return 0;
        }
    }

    public static void applySnackbarTheme(Context context, Snackbar snackbar) {
        snackbar.setBackgroundTint(resolveColor(context, R.attr.colorPrimaryContainer))
            .setTextColor(resolveColor(context, R.attr.colorOnSurface))
            .setActionTextColor(resolveColor(context, R.attr.colorPrimary));
    }

    private static int resolveColor(Context context, int color) {
        TypedValue typedValue = new TypedValue();
        context.getTheme().resolveAttribute(color, typedValue, true);
        return typedValue.data;
    }
}
