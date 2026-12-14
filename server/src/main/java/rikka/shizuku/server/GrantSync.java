package rikka.shizuku.server;

/** Decides what the server stores at start for an app that requests the permission. */
final class GrantSync {

    private GrantSync() {
    }

    /**
     * @param stored         the stored permission flags of the UID
     * @param runtimeGranted whether the app holds the runtime permission
     * @param reliable       false on ROMs that report every runtime permission as denied, which would reset
     *                       all stored decisions
     * @param adopt          true on the first start with a config from before version 3: a runtime
     *                       permission alone counted as a grant then, so it is taken over once
     * @return the permission flags to store
     */
    static int flags(int stored, boolean runtimeGranted, boolean reliable, boolean adopt) {
        if (!reliable) {
            return stored;
        }
        // Only a grant made in the manager counts. The runtime permission can be granted elsewhere.
        if (runtimeGranted && (adopt || (stored & ConfigManager.FLAG_ALLOWED) != 0)) {
            return ConfigManager.FLAG_ALLOWED;
        }
        // "Don't ask again" has no runtime permission behind it and must outlive the server.
        return stored & ConfigManager.FLAG_DENIED;
    }

    /** Whether a change of the flags of an entry has to be written at once instead of with the usual delay. */
    static boolean permissionChanged(int oldFlags, int newFlags) {
        return ((oldFlags ^ newFlags) & ConfigManager.MASK_PERMISSION) != 0;
    }
}
