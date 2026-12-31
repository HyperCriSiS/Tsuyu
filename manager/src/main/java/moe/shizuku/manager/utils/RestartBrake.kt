package moe.shizuku.manager.utils

/**
 * Tells the watchdog when to stop restarting a server that ends again right after each start: that costs battery and
 * brings a notification every time, but no server that stays. Some devices end it each time a cable is plugged in or the
 * screen turns off, and there a later start does stay, so the pause is not for good.
 */
class RestartBrake {

    private var quickEnds = 0

    val paused get() = quickEnds >= QUICK_ENDS

    /** Whether the pause has already ended once by itself, so another one is no news. */
    var retried = false
        private set

    /** The server ended after [upMs]. */
    fun onEnd(upMs: Long) {
        if (upMs < QUICK_MS) quickEnds++ else reset()
    }

    /** Ends the pause for one more start: a server that ends quickly again brings the next pause at once. */
    fun retry() {
        quickEnds = QUICK_ENDS - 1
        retried = true
    }

    /** A start that did not come from the watchdog. */
    fun reset() {
        quickEnds = 0
        retried = false
    }

    companion object {
        const val QUICK_MS = 2 * 60_000L
        const val QUICK_ENDS = 3
        const val PAUSE_MS = 15 * 60_000L
    }
}
