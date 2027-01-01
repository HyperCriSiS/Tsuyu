package moe.shizuku.manager.home

import moe.shizuku.manager.home.WhatsNew.Action
import moe.shizuku.manager.utils.UpdateHelper.Version
import org.junit.Assert.assertEquals
import org.junit.Test

class WhatsNewTest {

    private fun action(seen: Int, updated: Boolean = true, enabled: Boolean = true, online: Boolean = true, attempts: Int = 0, read: Boolean = false) =
        WhatsNew.action(seen, 20, updated, enabled, online, attempts, read)

    @Test
    fun aFreshInstallStoresTheVersionAndShowsNothing() = assertEquals(Action.MARK_SEEN, action(WhatsNew.NEVER, updated = false))

    @Test
    fun anUpdateFromAVersionWithoutTheNotesLoadsThem() = assertEquals(Action.FETCH, action(WhatsNew.NEVER))

    @Test
    fun thatUpdateIsGivenUpAfterThreeAttemptsToo() = assertEquals(Action.MARK_SEEN, action(WhatsNew.NEVER, attempts = 3))

    @Test
    fun anUpdateLoadsTheNotes() = assertEquals(Action.FETCH, action(10))

    @Test
    fun aSeenVersionIsLeftAlone() = assertEquals(Action.NONE, action(20))

    @Test
    fun aDowngradeIsLeftAlone() = assertEquals(Action.NONE, action(30))

    @Test
    fun theSettingTurnedOffSkipsTheVersion() = assertEquals(Action.MARK_SEEN, action(10, enabled = false))

    @Test
    fun updateChecksTurnedOffSkipTheVersion() = assertEquals(Action.MARK_SEEN, action(10, online = false))

    @Test
    fun notesReadBeforeTheUpdateDoNotComeAgain() = assertEquals(Action.MARK_SEEN, action(10, read = true))

    @Test
    fun theThirdAttemptStillLoads() = assertEquals(Action.FETCH, action(10, attempts = 2))

    @Test
    fun afterThreeAttemptsTheVersionIsGivenUp() = assertEquals(Action.MARK_SEEN, action(10, attempts = 3))

    @Test
    fun attemptsCountForTheirVersionOnly() {
        assertEquals(2, WhatsNew.attempts(20, 20, 2))
        assertEquals(0, WhatsNew.attempts(20, 10, 2))
        assertEquals(0, WhatsNew.attempts(20, -1, 0))
    }

    @Test
    fun theTitleDropsTheSuffix() {
        assertEquals("14.3.3", WhatsNew.displayVersion("14.3.3-tsuyu"))
        assertEquals("14.3.2-beta", WhatsNew.displayVersion("14.3.2-beta-tsuyu"))
    }

    private val releases = listOf(
        Version(15, 2, 0) to "Two\r\n\r\nInstall it over your current version. Your settings stay.",
        Version(15, 2, 2) to "Three",
        Version(15, 2, 1) to "",
        Version(15, 1, 1) to "One",
        Version(15, 3, 0) to "Later",
    )

    @Test
    fun theNotesOfAllSkippedVersionsComeNewestFirst() =
        assertEquals("# 15.2.2\nThree\n\n# 15.2.0\nTwo", WhatsNew.collect(releases, Version(15, 1, 1), Version(15, 2, 2)))

    @Test
    fun theNotesOfOneVersionHaveNoHeading() {
        assertEquals("Three", WhatsNew.collect(releases, Version(15, 2, 1), Version(15, 2, 2)))
        assertEquals("Two", WhatsNew.collect(releases, null, Version(15, 2, 0)))
    }

    @Test
    fun aVersionWithoutNotesLeavesThoseBeforeIt() =
        assertEquals("# 15.2.0\nTwo", WhatsNew.collect(releases, Version(15, 1, 1), Version(15, 2, 1)))

    @Test
    fun theVersionCodeTellsTheVersion() {
        assertEquals(Version(15, 2, 1), Version.ofCode(1502016581))
        assertEquals(Version(14, 3, 2, beta = true), Version.ofCode(1403020420))
    }

    @Test
    fun theHeadingOfAVersionIsLarger() = assertEquals("<big><b>15.2.2</b></big><br><b>New</b>", WhatsNew.toHtml("# 15.2.2\n## New"))

    @Test
    fun codeLosesItsMarks() = assertEquals("The <tt>rish</tt> command", WhatsNew.toHtml("The `rish` command"))

    @Test
    fun headingsBulletsBoldAndLinksBecomeSimpleHtml() = assertEquals(
        "Intro<br><br><b>Fixes</b><br>\u2022 <b>Pairing</b> stops, see the guide<br>\u2022 Second",
        WhatsNew.toHtml("Intro\r\n\r\n## Fixes\r\n- **Pairing** stops, see [the guide](https://example.com/a)\n  * Second\n"),
    )

    @Test
    fun htmlInTheNotesIsShownAsText() = assertEquals("a &lt;b&gt; &amp; c", WhatsNew.toHtml("a <b> & c"))
}
