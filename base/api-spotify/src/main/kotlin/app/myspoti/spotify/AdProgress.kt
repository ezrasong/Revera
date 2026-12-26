package app.myspoti.spotify

/** Repeated state notifications can describe the same stuck ad. Only the audio clock
 * proves progress. A missing element needs a longer grace period during a page change. */
internal class AdProgress {
    private var observedSince: Long? = null
    private var lastTime: Double? = null
    private var lastRepair: Long? = null

    fun reset() {
        observedSince = null
        lastTime = null
    }

    fun stalled(now: Long, time: Double?): Boolean {
        if (observedSince == null || (time != null && time != lastTime)) observedSince = now
        if (time != null) lastTime = time
        val wait = if (lastTime == null) SpotifyPlayer.AD_FLAG_MAX_MS else 20_000L
        if (now - (observedSince ?: now) < wait) return false
        if (lastRepair?.let { now - it < 120_000L } == true) return false
        lastRepair = now
        reset()
        return true
    }
}
