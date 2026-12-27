package app.myspoti.spotify

/** Measures a local control through the first player start signal, never speaker output.
 * Only the most recent action can finish. No account or media identifiers are recorded. */
class PlaybackLatency(private val now: () -> Long = { System.nanoTime() / 1_000_000 }) {
    enum class Control { PLAY, NEXT, PREVIOUS, RESUME }
    enum class Backend { WEB, NATIVE }
    private data class Pending(val control: Control, val tap: Long, val dispatch: Long = 0,
        val backend: Backend? = null, val id: Int = 0)

    private var pending: Pending? = null
    private var sequence = 0
    private val latest = mutableMapOf<String, String>()

    @Synchronized fun begin(control: Control?) {
        pending = control?.let { Pending(it, now()) }
    }

    @Synchronized fun dispatch(backend: Backend): Int? {
        val action = pending ?: return null
        val sent = now()
        if (sent - action.tap !in 0..15_000L) return null
        pending = action.copy(dispatch = sent, backend = backend, id = ++sequence)
        return sequence
    }

    @Synchronized fun finish(id: Int, backend: Backend): String? {
        val action = pending?.takeIf { it.id == id && it.backend == backend } ?: return null
        pending = null
        val elapsed = now() - action.tap
        if (elapsed !in 0..15_000L) return null
        val key = "Playback timing ${backend.name.lowercase()} ${action.control.name.lowercase()}"
        val value = "dispatch=${action.dispatch - action.tap} ms, start=$elapsed ms"
        latest[key] = value
        return "$key: $value"
    }

    @Synchronized fun diagnostics() = latest.toList()
}
