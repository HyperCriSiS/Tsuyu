package rikka.shizuku.server;

import androidx.annotation.Nullable;

import java.util.List;

import rikka.shizuku.TsuyuConstants;

/**
 * The parts of its access the user left to an allowed app, as SCOPE values of {@link TsuyuConstants}. An
 * app that was never limited has no stored value and may use everything, also what is added later.
 */
public final class Scopes {

    public static final int ALL = (TsuyuConstants.SCOPE_EVENT_APP_OPS << 1) - 1;

    private Scopes() {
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

    /** Whether a change of the scopes takes something away, so that what runs with the old ones has to end. */
    static boolean reduces(@Nullable Integer before, @Nullable Integer after) {
        return after != null && ((before == null ? ALL : before) & ~after) != 0;
    }

    /** The scope of what a transaction of the Shizuku API uses, as {@code ShizukuService.usedName} names it. */
    static int ofUse(String used) {
        return ServerConstants.ACCESS_SHELL.equals(used) ? TsuyuConstants.SCOPE_SHELL
                : ServerConstants.ACCESS_USER_SERVICE.equals(used) ? TsuyuConstants.SCOPE_USER_SERVICE
                : TsuyuConstants.SCOPE_BINDER;
    }
}
