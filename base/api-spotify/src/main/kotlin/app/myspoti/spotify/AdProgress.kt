package app.myspoti.spotify

/** Measure the local media clock independently of repeated Connect state pushes.
 * Confirm a terminal media error on a second sample so a track switch can finish. */
internal class AdProgress {
    private var observedSince: Long? = null
    private var lastTime: Double? = null
    private var furthest = -1.0
    private var advancingSince = -1.0
    private var failedSince: Long? = null
    private var lastRepair: Long? = null
    private var pausedSince: Long? = null
    private var triedResume = false

    fun canResume(now: Long, pausedHere: Boolean): Boolean {
        if (!pausedHere) pausedSince = null
        if (!pausedHere || triedResume) return false
        val since = pausedSince ?: now.also { pausedSince = it }
        if (now - since < 1_000L) return false
        triedResume = true
        return true
    }

    /** The cooldown covers a single unresolved break. A later song can have a new failure. */
    fun musicAdvanced() { lastRepair = null }

    fun reset() {
        pausedSince = null
        triedResume = false
        observedSince = null
        lastTime = null
        furthest = -1.0
        advancingSince = -1.0
        failedSince = null
    }

    fun stalled(now: Long, time: Double?, failed: Boolean = false): Boolean {
        // Some stalled players bounce between the same few timestamps forever.
        // A second clip can also start at zero. Accept a sustained new run of its clock.
        val moved = time?.takeIf { it.isFinite() }?.let { position ->
            if (lastTime?.let { position < it } != false) advancingSince = position
            val advanced = position > furthest ||
                (position > (lastTime ?: -1.0) && position - advancingSince >= 4.0)
            if (advanced) furthest = position
            lastTime = position
            advanced
        } ?: false
        if (observedSince == null || moved) observedSince = now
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
