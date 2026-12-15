package moe.shizuku.manager.utils

/** Keeps the callbacks of package installer operations apart, so each result reaches the operation that asked. */
class InstallCallbacks {
    class Entry(
        val onResult: ((Boolean, String?) -> Unit)?,
        /** Set for an install that must not ask the user. */
        val onUserAction: (() -> Unit)?,
        /** The installer session, or -1 when the operation has none. */
        val sessionId: Int = -1,
    )

    private val entries = HashMap<Int, Entry>()
    // A random start keeps a late result from an earlier process off the keys of this one.
    private var lastKey = kotlin.random.Random.nextInt()

    @Synchronized
    fun add(entry: Entry): Int {
        entries[++lastKey] = entry
        return lastKey
    }

    @Synchronized
    fun get(key: Int, sessionId: Int = -1): Entry? =
        entries[key]?.takeIf { sessionId == -1 || it.sessionId == -1 || it.sessionId == sessionId }

    @Synchronized
    fun remove(key: Int, sessionId: Int = -1): Entry? = get(key, sessionId)?.also { entries.remove(key) }
}
