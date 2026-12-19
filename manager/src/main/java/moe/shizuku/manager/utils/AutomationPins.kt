package moe.shizuku.manager.utils

import android.content.SharedPreferences

/**
 * Binds an automation app to the certificates it was signed with when it first sent an intent with the
 * right token. Only for a sender Android names, which is one that shares its identity with the broadcast.
 * Kept on this device, next to the token, and forgotten with it.
 */
object AutomationPins {

    private const val PREFIX = "automation_pin_"

    internal fun encode(signers: Collection<String>) = signers.sorted().joinToString(",")

    /** Null if nothing is pinned yet. Otherwise whether the sender is signed as it was when it was pinned. */
    internal fun matches(pinned: String?, signers: Collection<String>): Boolean? =
        if (pinned == null) null else signers.isNotEmpty() && pinned == encode(signers)

    /**
     * Whether the intent of [sender] counts. The first one pins its [signers], which are the SHA-256 of its
     * certificates and empty if they can't be read. Then nothing is pinned and the token alone decides.
     */
    fun accept(prefs: SharedPreferences, sender: String, signers: Collection<String>): Boolean {
        matches(prefs.getString(PREFIX + sender, null), signers)?.let { return it }
        if (signers.isNotEmpty()) prefs.edit().putString(PREFIX + sender, encode(signers)).apply()
        return true
    }

    @JvmStatic
    fun clear(prefs: SharedPreferences) {
        val editor = prefs.edit()
        prefs.all.keys.filter { it.startsWith(PREFIX) }.forEach(editor::remove)
        editor.apply()
    }
}
