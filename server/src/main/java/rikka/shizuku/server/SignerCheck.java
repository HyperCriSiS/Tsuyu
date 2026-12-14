package rikka.shizuku.server;

import java.util.Collection;
import java.util.HashSet;

/**
 * Decides whether a stored grant still belongs to the app that is installed now.
 * Digests are SHA-256 over the signing certificates.
 */
public final class SignerCheck {

    public enum Result {
        /** The stored digests are the current signers. */
        MATCH,
        /** The grant stays and the current digests are to be stored. */
        ADOPT,
        /** The app is signed by someone else; the grant is stale. */
        MISMATCH
    }

    private SignerCheck() {
    }

    /**
     * @param stored  digests saved with the grant, null or empty for a grant from before digests were saved
     * @param current digests of the current signers
     * @param history digests of the signing certificate history (key rotation), may be empty
     */
    public static Result check(Collection<String> stored, Collection<String> current, Collection<String> history) {
        if (stored == null || stored.isEmpty()) {
            return Result.ADOPT;
        }
        if (new HashSet<>(stored).equals(new HashSet<>(current))) {
            return Result.MATCH;
        }
        return history.containsAll(stored) ? Result.ADOPT : Result.MISMATCH;
    }
}
