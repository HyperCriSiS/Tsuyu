package moe.shizuku.manager.utils

import moe.shizuku.manager.utils.UpdateHelper.Version
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class VersionTest {
    private fun v(tag: String) = Version.parse(tag)!!

    @Test
    fun stableIsNewerThanBetaOfSameVersion() {
        assertTrue(v("v13.8.0-tsuyu") > v("v13.8.0-beta-tsuyu"))
    }

    @Test
    fun betaIsNewerThanOlderStable() {
        assertTrue(v("v13.8.0-beta-tsuyu") > v("v13.7.2-tsuyu"))
    }

    @Test
    fun parsesVersionNameAndTag() {
        assertEquals(v("13.8.0-beta-tsuyu"), v("v13.8.0-beta-tsuyu"))
        assertEquals(Version(13, 7, 2), v("13.7.2-tsuyu"))
    }

    @Test
    fun toStringRoundTrips() {
        for (tag in listOf("13.8.0-beta-tsuyu", "13.7.2-tsuyu", "13.7.2.r5")) {
            assertEquals(v(tag), v(v(tag).toString()))
        }
    }

    @Test
    fun aReleaseWithAnotherAppStillUpdatesTsuyu() {
        fun apk(vararg names: String) =
            UpdateHelper.GitHubRelease("v14.4.0-tsuyu", false, names.map { UpdateHelper.GitHubAsset(it, "https://example.com/$it", "") }).apk()?.name
        val tsuyu = "shizuku-v14.4.0-tsuyu.apk"
        assertEquals(tsuyu, apk(tsuyu))
        assertEquals(tsuyu, apk("apicheck-checker-release.apk", "$tsuyu.sha256", tsuyu))
        assertEquals(null, apk("apicheck-checker-release.apk"))
        assertEquals(null, apk())
    }

    @Test
    fun anUnknownVersionGivesNoAnswer() {
        val v = Version.parse("14.0.2")
        assertEquals(null, Version.isNewer(null, v))
        assertEquals(null, Version.isNewer(v, null))
        assertEquals(false, Version.isNewer(v, v))
        assertEquals(true, Version.isNewer(Version.parse("14.0.3"), v))
    }
}
