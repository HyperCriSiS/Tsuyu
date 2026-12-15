package moe.shizuku.manager.utils

/** Keeps the callbacks of package installer operations apart, so each result reaches the operation that asked. */
class InstallCallbacks {
    class Entry(
        val onResult: ((Boolean, String?) -> Unit)?,
        /** Set for an install that must not ask the user. */
        val onUserAction: (() -> Unit)?,
    )

    private val entries = HashMap<Int, Entry>()
    private var lastKey = 0

    @Synchronized
    fun add(entry: Entry): Int {
        entries[++lastKey] = entry
        return lastKey
    }

    @Synchronized
    fun get(key: Int): Entry? = entries[key]

    @Synchronized
    fun remove(key: Int): Entry? = entries.remove(key)
}
