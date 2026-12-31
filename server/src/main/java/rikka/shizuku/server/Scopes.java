package rikka.shizuku.server;

import androidx.annotation.Nullable;

import java.util.List;

import rikka.shizuku.ShizukuApiConstants;
import rikka.shizuku.TsuyuConstants;
import rikka.shizuku.server.util.UserHandleCompat;

/**
 * The parts of its access the user left to an allowed app, as SCOPE values of {@link TsuyuConstants}. An
 * app that was never limited has no stored value and may use everything, also what is added later.
 */
public final class Scopes {

    public static final int ALL = (TsuyuConstants.SCOPE_APP_DATA << 1) - 1;

    /** All scopes of API 1. A backup from then holds it for an app that was not limited. */
    static final int ALL_API_1 = (TsuyuConstants.SCOPE_EVENT_APP_OPS << 1) - 1;

    /** The scopes of a backup as they are meant now: an app that was not limited stays so. */
    public static int fromBackup(int scopes) {
        return scopes == ALL_API_1 ? ALL : scopes;
    }

    private Scopes() {
    }

    /** The manager of the main user manages the apps of every user, one of another user only its own. */
    static boolean managerMayManage(int managerUid, int uid) {
        int user = UserHandleCompat.getUserId(managerUid);
        return user == 0 || user == UserHandleCompat.getUserId(uid);
    }

    /** @param stored the stored scopes of the app, null if it was never limited */
    public static boolean allows(@Nullable Integer stored, int scope) {
        return stored == null || (stored & scope) == scope;
    }

    /**
     * @param allowed    the interfaces the user named, null or empty for all
     * @param descriptor the interface of the binder the app wants to call, null if it has none
     */
    public static boolean allowsService(@Nullable List<String> allowed, @Nullable String descriptor) {
        return allowed == null || allowed.isEmpty() || allowed.contains(descriptor);
    }

    /** Whether the user is the one the calling app runs in. */
    static boolean ownUser(int callingUid, int userId) {
        return UserHandleCompat.getUserId(callingUid) == userId;
    }

    /** Enough to take only a few of the system services from an app: a device has about 240, some more. */
    public static final int MAX_SERVICES = 512;
    public static final int MAX_SERVICE_LENGTH = 200;

    /** Whether the named system services are few and short enough to store. Null and empty mean all services. */
    static boolean validServices(@Nullable List<String> services) {
        if (services == null) {
            return true;
        }
        if (services.size() > MAX_SERVICES) {
            return false;
        }
        for (String service : services) {
            if (service == null || service.length() > MAX_SERVICE_LENGTH) {
                return false;
            }
        }
        return true;
    }

    /** Whether a change of the scopes takes something away, so that what runs with the old ones has to end. */
    static boolean reduces(@Nullable Integer before, @Nullable Integer after) {
        return after != null && ((before == null ? ALL : before) & ~after) != 0;
    }

    /**
     * Whether a change of the scopes has to end what the app runs. An app without access runs nothing through
     * the server: it may be waiting for the answer to its request, which a stop would take from it.
     *
     * @param reduces       the change takes a scope or a system service away
     * @param allowed       the app is allowed all the time
     * @param timed         the app has a grant for a limited time that still lasts
     * @param clientAllowed a process of the app is allowed, as after "Only this time"
     */
    static boolean endsUse(boolean reduces, boolean allowed, boolean timed, boolean clientAllowed) {
        return reduces && (allowed || timed || clientAllowed);
    }

    /**
     * What a transaction of an app uses: the shell, a user service or, as an empty name, a system service.
     * Null if it uses nothing. Setting a system property is something the shell does. Reading one is not
     * limited.
     */
    @Nullable
    static String usedName(int code) {
        switch (code) {
            case ShizukuApiConstants.BINDER_TRANSACTION_transact:
                return "";
            case ServerConstants.TRANSACTION_newProcess:
            case ServerConstants.TRANSACTION_rishCreateHost:
            case ServerConstants.TRANSACTION_setSystemProperty:
                return ServerConstants.ACCESS_SHELL;
            case ServerConstants.TRANSACTION_addUserService:
                return ServerConstants.ACCESS_USER_SERVICE;
            default:
                return null;
        }
    }

    /**
     * Whether a change of the named system services takes one away. No named service means all of them.
     *
     * @param before null or empty for all
     * @param after  null or empty for all
     */
    static boolean reducesServices(@Nullable List<String> before, @Nullable List<String> after) {
        return after != null && !after.isEmpty() && (before == null || before.isEmpty() || !after.containsAll(before));
    }

    /** The scope of what a transaction of the Shizuku API uses, as {@link #usedName} names it. */
    static int ofUse(String used) {
        return ServerConstants.ACCESS_SHELL.equals(used) ? TsuyuConstants.SCOPE_SHELL
                : ServerConstants.ACCESS_USER_SERVICE.equals(used) ? TsuyuConstants.SCOPE_USER_SERVICE
                : TsuyuConstants.SCOPE_BINDER;
    }
}
