package rikka.shizuku.server;

/** Decides what the server stores at start for an app that requests the permission. */
final class GrantSync {

    /** The flags that describe a decision. */
    static final int MASK = ConfigManager.MASK_PERMISSION | ServerConstants.FLAG_CONFIG_ONLY;

    private GrantSync() {
    }

    /**
     * @param stored         the stored flags of the UID within {@link #MASK}
     * @param runtimeGranted whether the app holds the runtime permission
     * @param reliable       false on ROMs that report every runtime permission as denied, which would reset
     *                       all stored decisions
     * @param adopt          true on the first start with a config from before version 3: a runtime
     *                       permission alone counted as a grant then, so it is taken over once
     * @return the flags to store within {@link #MASK}
     */
    static int flags(int stored, boolean runtimeGranted, boolean reliable, boolean adopt) {
        if (!reliable) {
            return stored;
        }
        // "Allow anyway" was chosen in the manager because adb may not grant the runtime permission.
        if ((stored & ConfigManager.FLAG_ALLOWED) != 0 && (stored & ServerConstants.FLAG_CONFIG_ONLY) != 0) {
            return stored;
        }
        // Only a grant made in the manager counts. The runtime permission can be granted elsewhere.
        if (runtimeGranted && (adopt || (stored & ConfigManager.FLAG_ALLOWED) != 0)) {
            return ConfigManager.FLAG_ALLOWED;
        }
        // "Don't ask again" has no runtime permission behind it and must outlive the server.
        return stored & ConfigManager.FLAG_DENIED;
    }

    /**
     * Whether the user took the access away in the settings of Android. Only a runtime permission that was there and is
     * gone says so: some devices take the grant and do not keep it.
     *
     * @param stored   the stored flags of the UID
     * @param held     whether this server has seen the app with the runtime permission
     * @param granted  whether the app holds it now
     * @param reliable false on ROMs that report every runtime permission as denied
     */
    static boolean revokedInAndroid(int stored, boolean held, boolean granted, boolean reliable) {
        return held && !granted && reliable
                && (stored & ConfigManager.FLAG_ALLOWED) != 0 && (stored & ServerConstants.FLAG_CONFIG_ONLY) == 0;
    }

    /** Whether a change of the flags of an entry has to be written at once instead of with the usual delay. */
    static boolean permissionChanged(int oldFlags, int newFlags) {
        return ((oldFlags ^ newFlags) & ConfigManager.MASK_PERMISSION) != 0;
    }
}
