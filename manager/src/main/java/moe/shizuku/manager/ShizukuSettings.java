package moe.shizuku.manager;

import android.content.ComponentName;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.os.Build;
import android.text.TextUtils;
import androidx.annotation.IntDef;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AppCompatDelegate;
import java.lang.annotation.Retention;
import java.util.Collections;
import java.util.Locale;
import java.util.Set;
import moe.shizuku.manager.receiver.WatchdogReturnReceiver;
import moe.shizuku.manager.service.WatchdogService;
import moe.shizuku.manager.receiver.BootCompleteReceiver;
import moe.shizuku.manager.receiver.ManualStartReceiver;
import moe.shizuku.manager.receiver.ManualStopReceiver;
import moe.shizuku.manager.receiver.ManualStatusReceiver;
import moe.shizuku.manager.utils.AutomationPins;
import moe.shizuku.manager.utils.Token;
import moe.shizuku.manager.utils.EmptySharedPreferencesImpl;
import moe.shizuku.manager.utils.EnvironmentUtils;
import moe.shizuku.manager.utils.ShizukuStateMachine;
import static java.lang.annotation.RetentionPolicy.SOURCE;

public class ShizukuSettings {

    public static final String NAME = "settings";
    public static class Keys {
        public static final String KEY_START_ON_BOOT = "start_on_boot";
        public static final String KEY_REMIND_AFTER_BOOT = "remind_after_boot";
        public static final String KEY_BOOT_MODE = "boot_mode";
        public static final String KEY_WATCHDOG = "watchdog";
        public static final String KEY_RESTART_AFTER_UPDATE = "restart_after_update";
        public static final String KEY_IDLE_STOP = "idle_stop";
        public static final String KEY_LIVENESS_PROBE = "liveness_probe";
        public static final String KEY_LIVENESS_SCREEN_OFF = "liveness_screen_off";
        public static final String KEY_LIVENESS_INTERVAL = "liveness_interval";
        public static final String KEY_LIVENESS_INTERVAL_CUSTOM = "liveness_interval_custom";
        public static final String KEY_SERVER_EXPECTED_BOOT = "server_expected_boot";
        // Not "close_tcp_port": that was a plain flag, which says nothing about which port to close.
        public static final String KEY_CLOSE_TCP_PORT = "close_tcp_port_at";
        public static final String KEY_WIRELESS_ON_FOR_SEARCH = "wireless_on_for_search_boot";
        public static final String KEY_TCP_MODE = "tcp_mode";
        public static final String KEY_ADB_ROOT = "adb_root";
        public static final String KEY_TCP_PORT = "tcp_port";
        public static final String KEY_AUTO_DISABLE_USB_DEBUGGING = "auto_disable_usb_debugging";
        public static final String KEY_KEEP_WIRELESS_DEBUGGING = "keep_wireless_debugging";
        public static final String KEY_TRUSTED_WIFI_ONLY = "trusted_wifi_only";
        public static final String KEY_TRUSTED_NETWORKS = "trusted_networks";
        /** The choice on the settings screen. Stored in the two keys above, see TrustedWifi.Mode. */
        public static final String KEY_WIRELESS_MODE = "wireless_mode";
        public static final String KEY_START_ON_APP = "start_on_app";
        public static final String KEY_START_ON_APP_PACKAGES = "start_on_app_packages";
        public static final String KEY_LANGUAGE = "language";
        public static final String KEY_TRANSLATION = "translation";
        public static final String KEY_TRANSLATION_CONTRIBUTORS = "translation_contributors";
        public static final String KEY_LIGHT_THEME = "light_theme";
        public static final String KEY_NIGHT_MODE = "night_mode";
        public static final String KEY_BLACK_NIGHT_THEME = "black_night_theme";
        public static final String KEY_USE_SYSTEM_COLOR = "use_system_color";
        public static final String KEY_GOLD_STYLE = "gold_style";
        public static final String KEY_UPDATE_MODE = "update_mode";
        public static final String KEY_WHATS_NEW = "whats_new";
        public static final String KEY_HELP = "help";
        public static final String KEY_REPORT_BUG = "report_bug";
        public static final String KEY_LEGACY_PAIRING = "legacy_pairing";
        public static final String KEY_CONFIRM_GRANTS = "confirm_grants";
        public static final String KEY_APP_LOCK = "app_lock";
        public static final String KEY_BLOCK_REQUESTS = "block_requests";
        public static final String KEY_ANNOUNCE_STATE = "announce_state";
        public static final String KEY_APPS_SEARCH = "apps_search";
    }

    public static class UpdateMode {
        public static final int OFF = 0;
        public static final int STABLE = 1;
        public static final int BETA = 2;
    }

    private static SharedPreferences sPreferences;
    // Stays on this device: the backup rules only name the settings file.
    private static SharedPreferences sLocalPreferences;
    // Where the backups are. Android's own backup carries it, so a new or reset device finds them again.
    private static SharedPreferences sBackupPointer;
    private static final String KEY_AUTOMATION_OFF_WITHOUT_TOKEN = "automation_migrated_without_token";
    private static final String KEY_INSTALLATION_KNOWN = "installation_known";

    public static SharedPreferences getPreferences() {
        return sPreferences;
    }

    public static SharedPreferences getLocalPreferences() {
        return sLocalPreferences;
    }

    public static SharedPreferences getBackupPointer() {
        return sBackupPointer;
    }

    @NonNull
    private static Context getSettingsStorageContext(@NonNull Context context) {
        Context storageContext;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            storageContext = context.createDeviceProtectedStorageContext();
        } else {
            storageContext = context;
        }

        storageContext = new ContextWrapper(storageContext) {
            @Override
            public SharedPreferences getSharedPreferences(String name, int mode) {
                try {
                    return super.getSharedPreferences(name, mode);
                } catch (IllegalStateException e) {
                    // SharedPreferences in credential encrypted storage are not available until after user is unlocked
                    return new EmptySharedPreferencesImpl();
                }
            }
        };

        return storageContext;
    }

    public static void initialize(Context context) {
        if (sPreferences == null) {
            Context storageContext = getSettingsStorageContext(context);
            sPreferences = storageContext.getSharedPreferences(NAME, Context.MODE_PRIVATE);
            sLocalPreferences = storageContext.getSharedPreferences("local", Context.MODE_PRIVATE);
            sBackupPointer = storageContext.getSharedPreferences("backup_pointer", Context.MODE_PRIVATE);
            // The token used to be in the settings file, which a backup carries to other devices.
            String token = sPreferences.getString("auth_token", null);
            if (token != null) {
                if (!sLocalPreferences.contains("auth_token")) sLocalPreferences.edit().putString("auth_token", token).apply();
                sPreferences.edit().remove("auth_token").apply();
            }
        }
    }

    /** Whether the settings may come from another installation, through Android's own backup. An update keeps its own. */
    static boolean isNewInstallation(boolean known, long firstInstallTime, long lastUpdateTime) {
        return !known && firstInstallTime == lastUpdateTime;
    }

    /**
     * On the first start of a new installation, drops what was only true for the one the settings come from: how its
     * server ran, and the start with chosen apps, for which this one has no usage access.
     */
    public static void forgetOtherInstallation(Context context) {
        try {
            PackageInfo pi = context.getPackageManager().getPackageInfo(context.getPackageName(), 0);
            if (!isNewInstallation(sLocalPreferences.getBoolean(KEY_INSTALLATION_KNOWN, false), pi.firstInstallTime, pi.lastUpdateTime)) return;
        } catch (PackageManager.NameNotFoundException e) {
            return;
        }
        sPreferences.edit().remove(Keys.KEY_SERVER_EXPECTED_BOOT).remove("boot_log").remove("mode").remove("start_on_boot_offered")
            .remove("activity_log_running").remove(Keys.KEY_START_ON_APP).apply();
        sLocalPreferences.edit().putBoolean(KEY_INSTALLATION_KNOWN, true).apply();
    }

    @IntDef({
        LaunchMethod.UNKNOWN,
        LaunchMethod.ROOT,
        LaunchMethod.ADB,
    })
    @Retention(SOURCE)
    public @interface LaunchMethod {
        int UNKNOWN = -1;
        int ROOT = 0;
        int ADB = 1;
    }

    @LaunchMethod
    public static int getLastLaunchMode() {
        return getPreferences().getInt("mode", LaunchMethod.UNKNOWN);
    }

    public static void setLastLaunchMode(@LaunchMethod int method) {
        getPreferences().edit().putInt("mode", method).apply();
    }

    public static boolean getAutoDisableUsbDebugging() {
        return getPreferences().getBoolean(Keys.KEY_AUTO_DISABLE_USB_DEBUGGING, false);
    }
    
    public static boolean getKeepWirelessDebugging() {
        return getPreferences().getBoolean(Keys.KEY_KEEP_WIRELESS_DEBUGGING, false);
    }

    /** True only the first time: the home list then tells once that a tap on an app limits its access. */
    public static boolean takeScopesHint() {
        if (getPreferences().getBoolean("scopes_hint_shown", false)) return false;
        getPreferences().edit().putBoolean("scopes_hint_shown", true).apply();
        return true;
    }

    // Once ever, after a start, while start on boot is off: offer to turn it on.
    public static boolean takeStartOnBootOffer(Context context) {
        if (getStartOnBoot(context) || getPreferences().getBoolean("start_on_boot_offered", false)) return false;
        getPreferences().edit().putBoolean("start_on_boot_offered", true).apply();
        return true;
    }

    public static boolean getAppsSearch() {
        return getPreferences().getBoolean(Keys.KEY_APPS_SEARCH, false);
    }

    public static boolean getTrustedWifiOnly() {
        return getPreferences().getBoolean(Keys.KEY_TRUSTED_WIFI_ONLY, false);
    }

    public static Set<String> getTrustedNetworks() {
        return getPreferences().getStringSet(Keys.KEY_TRUSTED_NETWORKS, Collections.emptySet());
    }

    public static boolean getStartOnApp() {
        return getPreferences().getBoolean(Keys.KEY_START_ON_APP, false);
    }

    public static Set<String> getStartOnAppPackages() {
        return getPreferences().getStringSet(Keys.KEY_START_ON_APP_PACKAGES, Collections.emptySet());
    }

    public static String getLastPromptedVersion() {
        return getPreferences().getString("lastPromptedVersion", "");
    }

    public static void setLastPromptedVersion(String version) {
        getPreferences().edit().putString("lastPromptedVersion", version).apply();
    }

    public static String getAuthToken() {
        String authToken = sLocalPreferences.getString("auth_token", null);
        if (authToken == null || authToken.isEmpty()) {
            authToken = generateAuthToken();
        }
        return authToken;
    }

    public static String generateAuthToken() {
        String token = Token.generateToken();
        sLocalPreferences.edit().putString("auth_token", token).apply();
        // The apps that were bound to their signer have to be set up again with the new token.
        AutomationPins.clear(sLocalPreferences);
        // A token made here is no restored one, so it must not switch the intents on.
        sLocalPreferences.edit().remove(KEY_AUTOMATION_OFF_WITHOUT_TOKEN).apply();
        return token;
    }

    private static final Class<?>[] AUTOMATION_RECEIVERS = {ManualStartReceiver.class, ManualStopReceiver.class, ManualStatusReceiver.class};

    public static boolean getAutomationIntents(Context context) {
        ComponentName receiver = new ComponentName(context, AUTOMATION_RECEIVERS[0]);
        return context.getPackageManager().getComponentEnabledSetting(receiver) == PackageManager.COMPONENT_ENABLED_STATE_ENABLED;
    }

    public static void setAutomationIntents(Context context, boolean enable) {
        for (Class<?> receiver : AUTOMATION_RECEIVERS) {
            context.getPackageManager().setComponentEnabledSetting(
                new ComponentName(context, receiver),
                enable ? PackageManager.COMPONENT_ENABLED_STATE_ENABLED : PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
                PackageManager.DONT_KILL_APP
            );
        }
        sLocalPreferences.edit().remove(KEY_AUTOMATION_OFF_WITHOUT_TOKEN).apply();
    }

    // The receivers used to be always on. Whoever has a token has used automation and keeps them;
    // everyone else gets them switched off. A token that arrives later through a restore, after the
    // migration switched them off for lack of one, switches them on once. Null keeps the stored choice.
    @Nullable
    static Boolean automationIntentsAfterUpdate(int componentState, @Nullable String authToken, boolean offWithoutToken) {
        boolean hasToken = authToken != null && !authToken.isEmpty();
        if (componentState == PackageManager.COMPONENT_ENABLED_STATE_DEFAULT) return hasToken;
        if (componentState == PackageManager.COMPONENT_ENABLED_STATE_DISABLED && offWithoutToken && hasToken) return true;
        return null;
    }

    /** Whether a receiver is on while the first one is off, or the other way round. */
    static boolean automationReceiversDiffer(int[] states) {
        boolean first = states[0] == PackageManager.COMPONENT_ENABLED_STATE_ENABLED;
        for (int state : states) {
            if ((state == PackageManager.COMPONENT_ENABLED_STATE_ENABLED) != first) return true;
        }
        return false;
    }

    public static void migrateAutomationIntents(Context context) {
        // Without readable settings the token is unknown; decide on a later start.
        if (getPreferences() instanceof EmptySharedPreferencesImpl) return;
        int state = context.getPackageManager().getComponentEnabledSetting(new ComponentName(context, AUTOMATION_RECEIVERS[0]));
        Boolean enable = automationIntentsAfterUpdate(state, sLocalPreferences.getString("auth_token", null),
            sLocalPreferences.getBoolean(KEY_AUTOMATION_OFF_WITHOUT_TOKEN, false));
        if (enable == null) {
            // A receiver added in an update starts off and has to follow the switch the user already set.
            int[] states = new int[AUTOMATION_RECEIVERS.length];
            for (int i = 0; i < states.length; i++) {
                states[i] = context.getPackageManager().getComponentEnabledSetting(new ComponentName(context, AUTOMATION_RECEIVERS[i]));
            }
            if (automationReceiversDiffer(states)) setAutomationIntents(context, state == PackageManager.COMPONENT_ENABLED_STATE_ENABLED);
            return;
        }
        setAutomationIntents(context, enable);
        if (!enable) sLocalPreferences.edit().putBoolean(KEY_AUTOMATION_OFF_WITHOUT_TOKEN, true).apply();
    }

    public static boolean getStartOnBoot(Context context) {
        ComponentName bootCompleteReceiver = new ComponentName(context.getPackageName(), BootCompleteReceiver.class.getName());
        int state = context.getPackageManager().getComponentEnabledSetting(bootCompleteReceiver);
        return state == PackageManager.COMPONENT_ENABLED_STATE_ENABLED;
    }

    public static void setStartOnBoot(Context context, boolean enable) {
        ComponentName bootCompleteReceiver = new ComponentName(context.getPackageName(), BootCompleteReceiver.class.getName());
        context.getPackageManager().setComponentEnabledSetting(
            bootCompleteReceiver,
            enable ? PackageManager.COMPONENT_ENABLED_STATE_ENABLED : PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
            PackageManager.DONT_KILL_APP
        );
        getPreferences().edit().putBoolean(Keys.KEY_START_ON_BOOT, enable).apply();
        // Also when it goes off, because the reminder then takes over.
        setBootHandled();
    }

    /** The boot count of the last boot that start on boot or the reminder acted on or was turned on in, or -1. */
    public static int getHandledBoot() {
        return sLocalPreferences.getInt("handled_boot", -1);
    }

    // Local: a count that a backup brings from another device may be the next one here, and that boot would be missed.
    public static void setBootHandled() {
        sLocalPreferences.edit().putInt("handled_boot", ShizukuStateMachine.INSTANCE.currentBoot()).apply();
    }
    
    public static boolean getRemindAfterBoot() {
        return getPreferences().getBoolean(Keys.KEY_REMIND_AFTER_BOOT, false);
    }

    // At boot only open the TCP port and leave the server down. Needs TCP mode. Not with "Turn off USB
    // debugging automatically": no server would stop and turn it off again.
    public static boolean getBootPrepareOnly() {
        return EnvironmentUtils.INSTANCE.isTlsSupported() && getPreferences().getInt(Keys.KEY_BOOT_MODE, 0) == 1 &&
                getTcpMode() && !getAutoDisableUsbDebugging();
    }

    public static boolean getWatchdog() {
        return getPreferences().getBoolean(Keys.KEY_WATCHDOG, false);
    }

    public static boolean isWatchdogRunning() {
        return WatchdogService.isRunning();
    }

    public static void setWatchdog(Context context, boolean enable) {
        WatchdogReturnReceiver.forget(context);
        if (enable) {
            WatchdogService.start(context);
        } else {
            WatchdogService.stop(context);
        }
        getPreferences().edit().putBoolean(Keys.KEY_WATCHDOG, enable).apply();
        return;
    }

    public static boolean getLivenessProbe() {
        return getPreferences().getBoolean(Keys.KEY_LIVENESS_PROBE, false);
    }

    public static boolean getLivenessScreenOff() {
        return getLivenessProbe() && getPreferences().getBoolean(Keys.KEY_LIVENESS_SCREEN_OFF, false);
    }

    // The value of the custom entry of the liveness interval list.
    public static final int LIVENESS_CUSTOM = 0;

    // Minutes between checks while the screen is off.
    public static int getLivenessIntervalMinutes() {
        int value = getPreferences().getInt(Keys.KEY_LIVENESS_INTERVAL, 30);
        if (value == LIVENESS_CUSTOM) value = getPreferences().getInt(Keys.KEY_LIVENESS_INTERVAL_CUSTOM, 30);
        return Math.max(15, Math.min(value, 24 * 60));
    }

    // Minutes without use after which the server stops itself, 0 for never.
    public static int getIdleStop() {
        return getPreferences().getInt(Keys.KEY_IDLE_STOP, 0);
    }

    public static boolean getRestartAfterUpdate() {
        return getPreferences().getBoolean(Keys.KEY_RESTART_AFTER_UPDATE, true);
    }

    // Boot count during which the server last ran and was not stopped on purpose, or -1.
    // Lets the watchdog tell a crash from a deliberate stop or a reboot, also after the manager restarts.
    public static int getServerExpectedBoot() {
        return getPreferences().getInt(Keys.KEY_SERVER_EXPECTED_BOOT, -1);
    }

    public static void setServerExpectedBoot(int bootCount) {
        getPreferences().edit().putInt(Keys.KEY_SERVER_EXPECTED_BOOT, bootCount).apply();
    }

    // Without wireless debugging a TCP port is the only way, so the settings offer no choice there. The stored one may
    // come from the backup of a newer device.
    public static boolean getTcpMode() {
        return !EnvironmentUtils.INSTANCE.isTlsSupported() || getPreferences().getBoolean(Keys.KEY_TCP_MODE, true);
    }

    public static void setTcpMode(boolean enable) {
        // Turning TCP mode off closes the port open at that moment once; later ports opened by others are left alone.
        int port = EnvironmentUtils.INSTANCE.getAdbTcpPort();
        SharedPreferences.Editor editor = getPreferences().edit().putBoolean(Keys.KEY_TCP_MODE, enable);
        if (!enable && port > 0) editor.putString(Keys.KEY_CLOSE_TCP_PORT, tcpPortId(port, ShizukuStateMachine.INSTANCE.currentBoot()));
        else editor.remove(Keys.KEY_CLOSE_TCP_PORT);
        editor.apply();
    }

    /** Whether starts over adb give the server root rights. Only where adbd can get them, see {@link EnvironmentUtils#isAdbRootSupported}. */
    public static boolean getAdbRoot() {
        return EnvironmentUtils.INSTANCE.isAdbRootSupported() && getPreferences().getBoolean(Keys.KEY_ADB_ROOT, false);
    }

    /** The last start gave the server root rights over adb. It has the user ID of one started with su, but the next start needs adb again. */
    public static boolean isServerOverAdbRoot() {
        return sLocalPreferences.getBoolean("server_over_adb_root", false);
    }

    public static void setServerOverAdbRoot(boolean value) {
        sLocalPreferences.edit().putBoolean("server_over_adb_root", value).apply();
    }

    // A port number alone does not tell whose port it is: after a reboot the same number is a new port.
    static String tcpPortId(int port, int boot) {
        return port + ":" + boot;
    }

    /** Whether a search for the port has turned wireless debugging on and has to turn it off again. Forgotten with a reboot. */
    public static boolean getWirelessOnForSearch() {
        return getLocalPreferences().getInt(Keys.KEY_WIRELESS_ON_FOR_SEARCH, NO_BOOT) == ShizukuStateMachine.INSTANCE.currentBoot();
    }

    public static void setWirelessOnForSearch(boolean on) {
        getLocalPreferences().edit().putInt(Keys.KEY_WIRELESS_ON_FOR_SEARCH, on ? ShizukuStateMachine.INSTANCE.currentBoot() : NO_BOOT).apply();
    }

    private static final int NO_BOOT = -2;

    /** Whether the TCP port that is open now is the one that turning TCP mode off was to close. */
    public static boolean getCloseTcpPort() {
        int port = EnvironmentUtils.INSTANCE.getAdbTcpPort();
        return port > 0 && tcpPortId(port, ShizukuStateMachine.INSTANCE.currentBoot())
                .equals(getPreferences().getString(Keys.KEY_CLOSE_TCP_PORT, null));
    }

    public static void clearCloseTcpPort() {
        getPreferences().edit().remove(Keys.KEY_CLOSE_TCP_PORT).apply();
    }

    public static int getTcpPort() {
        try {
            return Integer.parseInt(getPreferences().getString(Keys.KEY_TCP_PORT, "5555"));
        } catch (NumberFormatException e) {
            return 5555;
        }
    }

    public static void setTcpPort(@Nullable Integer port) {
        if (port != null) {
            getPreferences().edit().putString(Keys.KEY_TCP_PORT, Integer.toString(port)).apply();
        } else {
            getPreferences().edit().remove(Keys.KEY_TCP_PORT).apply();
        }
        
    }

    public static boolean getLegacyPairing() {
        return getPreferences().getBoolean(Keys.KEY_LEGACY_PAIRING, false);
    }

    public static boolean getConfirmGrants() {
        return getPreferences().getBoolean(Keys.KEY_CONFIRM_GRANTS, false);
    }

    // Before Android 11 there is no switch for it either, so a backup of a newer device does not count.
    public static boolean getAppLock() {
        return Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && getPreferences().getBoolean(Keys.KEY_APP_LOCK, false);
    }

    public static boolean getBlockRequests() {
        return getPreferences().getBoolean(Keys.KEY_BLOCK_REQUESTS, false);
    }

    public static boolean getAnnounceState() {
        return getPreferences().getBoolean(Keys.KEY_ANNOUNCE_STATE, false);
    }

    @AppCompatDelegate.NightMode
    public static int getNightMode() {
        int defValue = AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM;
        if (EnvironmentUtils.isWatch()) {
            defValue = AppCompatDelegate.MODE_NIGHT_YES;
        }
        return getPreferences().getInt(Keys.KEY_NIGHT_MODE, defValue);
    }

    public static Locale getLocale() {
        String tag = getPreferences().getString(Keys.KEY_LANGUAGE, null);
        // From Android 13 on the choice is in the default already, see AppLanguage.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU || TextUtils.isEmpty(tag) || "SYSTEM".equals(tag)) {
            return Locale.getDefault();
        }
        return Locale.forLanguageTag(tag);
    }

    public static int getUpdateMode() {
        return getPreferences().getInt(Keys.KEY_UPDATE_MODE, UpdateMode.STABLE);
    }

    public static boolean getWhatsNew() {
        return getPreferences().getBoolean(Keys.KEY_WHATS_NEW, true);
    }
}
