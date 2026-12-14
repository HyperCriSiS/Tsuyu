package moe.shizuku.manager.utils

/** Counts the answers of the liveness probe: a server that failed [LIMIT] times in a row is restarted. */
class LivenessProbe {

    private var failures = 0

    fun reset() {
        failures = 0
    }

    /** Takes one answer and returns whether the server should be restarted now. */
    fun onResult(ok: Boolean): Boolean {
        failures = if (ok) 0 else failures + 1
        if (failures < LIMIT) return false
        failures = 0
        return true
    }

    companion object {
        const val LIMIT = 2

        /** Milliseconds until the next probe is due, counted from the last one and not from now. */
        fun nextDelay(intervalMs: Long, lastProbe: Long, now: Long): Long =
            (lastProbe + intervalMs - now).coerceIn(0, intervalMs)
    }
}
