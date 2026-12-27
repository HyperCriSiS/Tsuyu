package rikka.shizuku.server;

import androidx.annotation.Nullable;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import rikka.hidden.compat.PackageManagerApis;
import rikka.shizuku.server.util.UserHandleCompat;
import rikka.shizuku.server.util.UsersCompat;

/** Tells whether an app is gone for its user. That ends what it runs and its access, so any doubt counts as a no. */
final class RemovedApps {

    private RemovedApps() {
    }

    static boolean isGone(int uid) {
        return isGone(uid, UsersCompat.readUserIds(), packages(uid));
    }

    /** The packages of the UID, null if the system did not answer. */
    @Nullable
    static List<String> packages(int uid) {
        try {
            String[] names = PackageManagerApis.getPackagesForUid(uid);
            return names == null ? Collections.emptyList() : Arrays.asList(names);
        } catch (Throwable tr) {
            return null;
        }
    }

    /**
     * @param users    the users of the device, null if the system did not answer
     * @param packages the packages of the UID, null if the system did not answer
     */
    static boolean isGone(int uid, @Nullable List<Integer> users, @Nullable List<String> packages) {
        // With its user the app is gone too, but the system still names it while another user has it.
        boolean userGone = users != null && users.contains(0) && !users.contains(UserHandleCompat.getUserId(uid));
        return userGone || (packages != null && packages.isEmpty());
    }

    /** Whether an entry for the stored packages has lost its app, also because the UID belongs to another one now. */
    static boolean isStale(int uid, List<String> stored, @Nullable List<Integer> users, @Nullable List<String> packages) {
        return isGone(uid, users, packages) || (packages != null && Collections.disjoint(stored, packages));
    }
}
