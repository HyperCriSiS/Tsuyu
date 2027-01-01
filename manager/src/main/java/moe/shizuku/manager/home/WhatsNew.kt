package moe.shizuku.manager.home

import moe.shizuku.manager.utils.UpdateHelper.Version

/** The decisions behind the release notes that the home screen shows once after an update. */
object WhatsNew {
    const val KEY_SEEN = "whats_new_seen"
    const val KEY_ATTEMPTS = "whats_new_attempts"
    const val KEY_ATTEMPTS_VERSION = "whats_new_attempts_version"

    /** No version was seen yet: a fresh install, or an update from a version without these notes. */
    const val NEVER = -1
    const val MAX_ATTEMPTS = 3

    enum class Action { NONE, MARK_SEEN, FETCH }

    /**
     * What to do for the [current] version code when [seen] is the last one handled. With nothing seen yet,
     * [updated] (Android installed the app more than once) tells an update from a fresh install. The notes come
     * from the network, so they are only loaded while the user has the setting ([enabled]) and the update checks
     * ([online]) on, and a version whose notes did not load in [MAX_ATTEMPTS] starts is given up. Who has [read]
     * them before the update does not get them again.
     */
    fun action(seen: Int, current: Int, updated: Boolean, enabled: Boolean, online: Boolean, attempts: Int, read: Boolean = false): Action = when {
        seen >= current -> Action.NONE
        seen == NEVER && !updated || !enabled || !online || read || attempts >= MAX_ATTEMPTS -> Action.MARK_SEEN
        else -> Action.FETCH
    }

    /** The loads already tried for the [current] version. Those counted for an older one do not count. */
    fun attempts(current: Int, storedVersion: Int, stored: Int): Int = if (storedVersion == current) stored else 0

    /** The version name as the title shows it. */
    fun displayVersion(versionName: String): String = versionName.replace("-tsuyu", "")

    /**
     * The notes of all versions after [since] up to [upTo] as one Markdown text, the newest first. Each gets its
     * version as a heading if there are several. Without [since] only those of [upTo].
     */
    fun collect(releases: List<Pair<Version, String>>, since: Version?, upTo: Version): String {
        val chosen = releases
            .filter { (version) -> version == upTo || since != null && version > since && version < upTo }
            .map { (version, notes) -> version to notes.replace(INSTALL, "").trim() }
            .filter { (_, notes) -> notes.isNotEmpty() }
            .sortedByDescending { it.first }
        return chosen.singleOrNull()?.takeIf { it.first == upTo }?.second
            ?: chosen.joinToString("\n\n") { (version, notes) -> "# $version\n$notes" }
    }

    /** How to install a version is no news inside the app. */
    private val INSTALL = Regex("""(?m)^Installs? (it )?over .*$""")
    private val LINK = Regex("""\[([^\]]+)]\([^)]*\)""")
    private val BOLD = Regex("""\*\*(.+?)\*\*""")
    private val CODE = Regex("""`([^`]+)`""")
    private val VERSION = Regex("""#\s+(.*)""")
    private val HEADING = Regex("""#+\s+(.*)""")
    private val BULLET = Regex("""[-*]\s+(.*)""")

    /** The Markdown of a release as simple HTML: bold headings and bold text, code, bullets, and links as their text. */
    fun toHtml(markdown: String): String = markdown.trim().lines().joinToString("<br>") { raw ->
        val line = raw.trim().replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
            .replace(LINK, "$1").replace(BOLD, "<b>$1</b>").replace(CODE, "<tt>$1</tt>")
        VERSION.matchEntire(line)?.let { "<big><b>${it.groupValues[1]}</b></big>" }
            ?: HEADING.matchEntire(line)?.let { "<b>${it.groupValues[1]}</b>" }
            ?: BULLET.matchEntire(line)?.let { "\u2022 ${it.groupValues[1]}" }
            ?: line
    }
}
