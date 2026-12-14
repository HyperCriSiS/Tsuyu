package rikka.shizuku.server;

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
}
