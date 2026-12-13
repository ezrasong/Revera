package app.myspoti.spotify

/** One budget for a loss of local playback, even if the page reloads or reports buffering again. */
internal class PlaybackRecovery {
    enum class Phase { IDLE, BUFFERING, SUSPENDED, RETRYING, FAILED }
    enum class Cause { BUFFERING, STALLED, TRANSITION, WEBVIEW }
    enum class Action { RETRY, RELOAD, FAIL }

    data class Episode(
        val id: Long = 0,
        val phase: Phase = Phase.IDLE,
        val since: Long = 0,
        val nextAt: Long = 0,
        val attempts: Int = 0,
        val cause: Cause? = null,
    )

    @Volatile var state = Episode()
        private set

    @Synchronized fun reset() {
        state = Episode(id = state.id + 1)
    }

    @Synchronized fun start(now: Long, cause: Cause, graceMs: Long = 0) {
        if (state.phase != Phase.IDLE) return
        state = Episode(state.id + 1, Phase.BUFFERING, now, now + graceMs, cause = cause)
    }

    @Synchronized fun check(now: Long, held: Boolean, busy: Boolean): Action? {
        val e = state
        if (e.phase == Phase.IDLE || e.phase == Phase.FAILED) return null
        if (now - e.since >= DEADLINE_MS || (!held && !busy && e.attempts == MAX_ATTEMPTS && now >= e.nextAt)) {
            state = e.copy(phase = Phase.FAILED)
            return Action.FAIL
        }
        val phase = if (held) Phase.SUSPENDED else if (busy || e.attempts > 0) Phase.RETRYING else Phase.BUFFERING
        state = e.copy(phase = phase)
        if (held || busy || now < e.nextAt) return null
        val attempt = e.attempts + 1
        state = e.copy(phase = Phase.RETRYING, attempts = attempt, nextAt = now + (BACKOFF_MS shl (attempt - 1)))
        return if (attempt == 1 && e.cause != Cause.WEBVIEW) Action.RETRY else Action.RELOAD
    }

    companion object {
        private const val DEADLINE_MS = 80_000L
        private const val BACKOFF_MS = 6_000L
        private const val MAX_ATTEMPTS = 2
    }
}
