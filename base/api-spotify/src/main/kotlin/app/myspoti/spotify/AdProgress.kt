package app.myspoti.spotify

/** Measure the local media clock independently of repeated Connect state pushes.
 * Confirm a terminal media error on a second sample so a track switch can finish. */
internal class AdProgress {
    private var observedSince: Long? = null
    private var lastTime: Double? = null
    private var failedSince: Long? = null
    private var lastRepair: Long? = null

    fun reset() {
        observedSince = null
        lastTime = null
        failedSince = null
    }

    fun stalled(now: Long, time: Double?, failed: Boolean = false): Boolean {
        val moved = time != null && time != lastTime
        if (observedSince == null || moved) observedSince = now
        if (time != null) lastTime = time
        failedSince = when {
            !failed -> null
            moved -> now
            else -> failedSince ?: now
        }
        val confirmedError = failedSince?.let { now - it >= 1_000L } == true
        val grace = if (lastTime == null) 12_000L else 8_000L
        if (!confirmedError && now - (observedSince ?: now) < grace) return false
        if (lastRepair?.let { now - it < 120_000L } == true) return false
        lastRepair = now
        reset()
        return true
    }
}
