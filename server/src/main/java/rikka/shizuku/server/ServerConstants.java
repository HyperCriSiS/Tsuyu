package rikka.shizuku.server;

import android.os.IBinder;

import moe.shizuku.server.BuildConfig;

public class ServerConstants {

    public static final int MANAGER_APP_NOT_FOUND = 50;

    public static final String PERMISSION = "moe.shizuku.manager.permission.API_V23";
    public static final String REQUEST_PERMISSION_ACTION = BuildConfig.MANAGER_APPLICATION_ID + ".intent.action.REQUEST_PERMISSION";

    /** Long in the permission confirmation result: the grant is for the whole UID and ends after this time. */
    public static final String REQUEST_PERMISSION_REPLY_EXPIRES_IN_MS = "moe.shizuku.privileged.api.EXPIRES_IN_MS";

    /** Boolean in the permission confirmation result: store the grant without the runtime permission. */
    public static final String REQUEST_PERMISSION_REPLY_CONFIG_ONLY = "moe.shizuku.privileged.api.CONFIG_ONLY";

    /**
     * Stored next to the permission flags: the grant was made where adb may not grant runtime permissions
     * and lives in the config only. Set and cleared together with the permission flags.
     */
    public static final int FLAG_CONFIG_ONLY = 1 << 4;

    /**
     * Flag of getFlagsForUid, reported only if the mask asks for it: the UID has a timed grant. The seconds
     * it still lasts follow above {@link #TIMED_SECONDS_SHIFT}. Never stored, and not part of the permission mask.
     */
    public static final int FLAG_TIMED = 1 << 3;
    public static final int TIMED_SECONDS_SHIFT = 8;

    public static final int BINDER_TRANSACTION_getApplications = 10001;

    /**
     * Manager of the main user only, so that another user or a work profile does not overwrite its
     * settings. Takes an int of USAGE_OPTION flags and the days after which an unused grant is revoked,
     * 0 for never.
     */
    public static final int BINDER_TRANSACTION_setUsageOptions = 10002;
    /**
     * Manager only. Takes the UID and returns a count, then per entry the name (String), how often it was
     * used (int) and the first and last time (long, wall clock).
     */
    public static final int BINDER_TRANSACTION_getAccessLog = 10003;
    /** Manager only. Takes the UID. */
    public static final int BINDER_TRANSACTION_clearAccessLog = 10004;

    // Codes of IShizukuService.aidl, whose generated constants are not visible outside their package,
    // of the attachApplication of clients before API 13 and of the first rish call, see Service.
    static final int TRANSACTION_newProcess = IBinder.FIRST_CALL_TRANSACTION + 7;
    static final int TRANSACTION_setSystemProperty = IBinder.FIRST_CALL_TRANSACTION + 10;
    static final int TRANSACTION_addUserService = IBinder.FIRST_CALL_TRANSACTION + 11;
    static final int TRANSACTION_attachApplication = IBinder.FIRST_CALL_TRANSACTION + 17;
    static final int TRANSACTION_attachApplicationLegacy = 14;
    static final int TRANSACTION_rishCreateHost = 30000;

    /** Record which system services the apps use. Turning it off drops what was recorded. */
    public static final int USAGE_OPTION_ACCESS_LOG = 1;
    /** Tell the manager which apps are using the server, see {@link #PROVIDER_METHOD_USAGE}. */
    public static final int USAGE_OPTION_INDICATOR = 1 << 1;
    /** Deny every request of an app that has no grant, without showing the dialog. */
    public static final int USAGE_OPTION_BLOCK_REQUESTS = 1 << 2;
    /** Tell the manager when the device joins a Wi-Fi network, see {@link #EXTRA_WIFI}. */
    public static final int USAGE_OPTION_WATCH_WIFI = 1 << 3;

    /** Method the server calls on the provider of the manager to report what the apps do. */
    public static final String PROVIDER_METHOD_USAGE = "usage";
    /** ArrayList of String: a package name for each app that is using the server right now. */
    public static final String EXTRA_ACTIVE = "active";
    /** ArrayList of String: a package name for each app whose unused grant was just revoked. */
    public static final String EXTRA_REVOKED = "revoked";
    /** ArrayList of String: the package name of an app whose request was just denied without asking the user. */
    public static final String EXTRA_BLOCKED = "blocked";
    /** ArrayList of String: the package name of an app whose user service did not start. */
    public static final String EXTRA_SERVICE_FAILED = "service_failed";
    /** Boolean: the device joined a Wi-Fi network. The call lasts until the manager has dealt with it. */
    public static final String EXTRA_WIFI = "wifi";
    /** Boolean: the stored grants are gone, and apps lost their access and limits with them. */
    public static final String EXTRA_GRANTS_LOST = "grants_lost";

    /** Names in the access log that are no system service. */
    public static final String ACCESS_SHELL = "shell";
    public static final String ACCESS_USER_SERVICE = "user_service";
    /** Before the name of a method of the Tsuyu service. */
    public static final String ACCESS_TSUYU = "tsuyu:";

    /** From the manager of the main user, one-way: a long, the milliseconds without use after which the server stops itself, 0 for never. */
    public static final int BINDER_TRANSACTION_setIdleTimeout = 10010;

    /** Manager only. Returns an int, the version code of the app the server was built with. */
    public static final int BINDER_TRANSACTION_getManagerVersionCode = 10011;

    /**
     * Manager only. Takes the UID and returns its {@link Scopes} (int), the system services it may call (String list, empty
     * for all) and whether the server has an entry for it (int, 1 or 0). Without one the app is new.
     */
    public static final int BINDER_TRANSACTION_getScopes = 10020;
    /** Manager only. Takes the UID, its {@link Scopes} (int) and the system services it may call (String list, empty for all). */
    public static final int BINDER_TRANSACTION_setScopes = 10021;
    /** Manager only. Takes UIDs (int array) and returns when each last used its access (long array), 0 for not known. */
    public static final int BINDER_TRANSACTION_getLastUses = 10022;

    /**
     * Long in every call the server makes to the manager on its own account, and in the request it shows.
     * The shell UID does not tell the server from an app that calls system services through it, so the
     * manager compares this with {@link #BINDER_TRANSACTION_getCallToken}. Never 0.
     */
    public static final String EXTRA_CALL_TOKEN = "moe.shizuku.privileged.api.CALL_TOKEN";
    /** Manager only. Returns a long: the {@link #EXTRA_CALL_TOKEN} of this run of the server. */
    public static final int BINDER_TRANSACTION_getCallToken = 10030;
    /**
     * Manager only. Takes a binder with the descriptor {@link #PROOF_DESCRIPTOR} and calls it with this
     * code and that descriptor. The manager accepts a binder as the server only after this call
     * reached it from the shell or root UID: an app can send any binder, but can't make that call.
     */
    public static final int BINDER_TRANSACTION_proveServer = 10031;
    public static final String PROOF_DESCRIPTOR = Service.PROOF_DESCRIPTOR;

    /** Method the server calls on the provider of the manager right before it exits because it was idle. */
    public static final String PROVIDER_METHOD_IDLE_STOP = "idleStop";
    /** Boolean of that call: the server is in use again and does not exit after all. */
    public static final String EXTRA_CANCELED = "canceled";
}
