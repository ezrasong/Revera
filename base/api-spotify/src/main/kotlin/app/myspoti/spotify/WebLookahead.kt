package app.myspoti.spotify

import app.myspoti.api.ItemKind
import app.myspoti.api.PlayerState
import app.myspoti.spotify.bridge.Bridge
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** One speculative request per current/next pair. Repeated state pushes never
 * restart the timer. A queue edit or page replacement supersedes pending work. */
internal class WebLookahead(
    private val bridge: Bridge,
    private val scope: CoroutineScope,
    private val allowed: () -> Boolean,
) {
    private data class Pairing(val page: Int, val current: String, val next: String)
    private var scheduled: Pairing? = null
    private var sent: Pairing? = null
    private var job: Job? = null

    @Synchronized fun clear() {
        job?.cancel()
        job = null
        scheduled = null
        sent = null
    }

    @Synchronized fun observe(state: PlayerState?) {
        val current = state?.item?.uri
        val next = state?.next?.takeIf { it.kind == ItemKind.TRACK || it.kind == ItemKind.EPISODE }
        val pair = if (current != null && next != null && !state.isPaused && !state.isBuffering && allowed())
            Pairing(bridge.pagesGone, current, next.uri) else null
        if (pair == scheduled) return
        job?.cancel()
        scheduled = pair
        if (pair == null || pair == sent) return
        job = scope.launch {
            val request = buildJsonObject {
                put("current", pair.current)
                put("next", pair.next)
            }
            for (wait in listOf(PRELOAD_AFTER_MS, 1_000L, 4_000L)) {
                delay(wait)
                synchronized(this@WebLookahead) {
                    if (pair != scheduled || bridge.pagesGone != pair.page || !allowed()) {
                        if (scheduled == pair) scheduled = null
                        return@launch
                    }
                    sent = pair
                }
                // Retry only an explicit refusal before submission, never a lost reply.
                val result = runCatching {
                    bridge.call("player.preloadNext", request, timeoutMs = 5_000, quiet = true)
                }.getOrNull()
                if (result != JsonPrimitive(false)) return@launch
            }
        }
    }
}
