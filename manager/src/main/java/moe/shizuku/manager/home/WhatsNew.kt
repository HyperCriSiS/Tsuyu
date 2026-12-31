package moe.shizuku.manager.home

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
     * ([online]) on, and a version whose notes did not load in [MAX_ATTEMPTS] starts is given up.
     */
    fun action(seen: Int, current: Int, updated: Boolean, enabled: Boolean, online: Boolean, attempts: Int): Action = when {
        seen >= current -> Action.NONE
        seen == NEVER && !updated || !enabled || !online || attempts >= MAX_ATTEMPTS -> Action.MARK_SEEN
        else -> Action.FETCH
    }

    /** The loads already tried for the [current] version. Those counted for an older one do not count. */
    fun attempts(current: Int, storedVersion: Int, stored: Int): Int = if (storedVersion == current) stored else 0

    /** The version name as the title shows it. */
    fun displayVersion(versionName: String): String = versionName.replace("-tsuyu", "")

    private val LINK = Regex("""\[([^\]]+)]\([^)]*\)""")
    private val BOLD = Regex("""\*\*(.+?)\*\*""")
    private val CODE = Regex("""`([^`]+)`""")
    private val HEADING = Regex("""#+\s+(.*)""")
    private val BULLET = Regex("""[-*]\s+(.*)""")

    /** The Markdown of a release as simple HTML: bold headings and bold text, code, bullets, and links as their text. */
    fun toHtml(markdown: String): String = markdown.trim().lines().joinToString("<br>") { raw ->
        val line = raw.trim().replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
            .replace(LINK, "$1").replace(BOLD, "<b>$1</b>").replace(CODE, "<tt>$1</tt>")
        HEADING.matchEntire(line)?.let { "<b>${it.groupValues[1]}</b>" }
            ?: BULLET.matchEntire(line)?.let { "\u2022 ${it.groupValues[1]}" }
            ?: line
    }
}
