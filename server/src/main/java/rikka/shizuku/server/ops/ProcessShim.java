package rikka.shizuku.server.ops;

/** Ends the processes of an app. */
public final class ProcessShim {

    private static final HiddenMethod KILL_UID = new HiddenMethod("activity", "android.app.IActivityManager", "killUid", "int,int,String");

    private ProcessShim() {
    }

    /**
     * Ends all processes of the uid, as Android does when a runtime permission is revoked. Unlike a force stop
     * this keeps the alarms and jobs of the app and its accessibility service, and the system may start it again.
     *
     * @throws Exception if this Android version has no such call or does not let this process use it
     */
    public static void killUid(int uid, String reason) throws Exception {
        KILL_UID.call(uid % 100000, uid / 100000, reason);
    }
}
