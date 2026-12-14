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
     * @return the permission flags to store
     */
    static int flags(int stored, boolean runtimeGranted, boolean reliable) {
        if (!reliable) {
            return stored;
        }
        if (runtimeGranted) {
            return ConfigManager.FLAG_ALLOWED;
        }
        // "Don't ask again" has no runtime permission behind it and must outlive the server.
        return stored & ConfigManager.FLAG_DENIED;
    }
}
