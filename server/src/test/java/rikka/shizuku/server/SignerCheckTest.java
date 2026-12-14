package rikka.shizuku.server;

import static org.junit.Assert.assertEquals;
import static java.util.Arrays.asList;
import static java.util.Collections.emptyList;

import org.junit.Test;

import rikka.shizuku.server.SignerCheck.Result;

public class SignerCheckTest {

    @Test
    public void entryWithoutDigestsAdoptsTheCurrentSigner() {
        assertEquals(Result.ADOPT, SignerCheck.check(null, asList("a"), emptyList()));
        assertEquals(Result.ADOPT, SignerCheck.check(emptyList(), asList("a"), asList("a")));
    }

    @Test
    public void sameSignerMatches() {
        assertEquals(Result.MATCH, SignerCheck.check(asList("a"), asList("a"), asList("a")));
        assertEquals(Result.MATCH, SignerCheck.check(asList("a"), asList("a"), emptyList()));
    }

    @Test
    public void severalSignersMatchInAnyOrder() {
        assertEquals(Result.MATCH, SignerCheck.check(asList("a", "b"), asList("b", "a"), emptyList()));
    }

    @Test
    public void differentSignerIsAMismatch() {
        assertEquals(Result.MISMATCH, SignerCheck.check(asList("a"), asList("b"), asList("b")));
        assertEquals(Result.MISMATCH, SignerCheck.check(asList("a"), asList("b"), emptyList()));
    }

    @Test
    public void rotatedKeyAdoptsTheNewSigner() {
        assertEquals(Result.ADOPT, SignerCheck.check(asList("a"), asList("b"), asList("a", "b")));
    }

    @Test
    public void rotationFromAnUnrelatedKeyIsAMismatch() {
        assertEquals(Result.MISMATCH, SignerCheck.check(asList("a"), asList("c"), asList("b", "c")));
    }

    @Test
    public void droppingOneOfSeveralSignersIsAMismatch() {
        assertEquals(Result.MISMATCH, SignerCheck.check(asList("a", "b"), asList("a"), asList("a")));
    }

    @Test
    public void sharedUidWithOnePackageRotatedAdopts() {
        // One package of the UID moved from a to b, the other still uses a.
        assertEquals(Result.ADOPT, SignerCheck.check(asList("a"), asList("a", "b"), asList("a", "b")));
        // The package that still used a is gone.
        assertEquals(Result.ADOPT, SignerCheck.check(asList("a", "b"), asList("b"), asList("a", "b")));
    }
}
