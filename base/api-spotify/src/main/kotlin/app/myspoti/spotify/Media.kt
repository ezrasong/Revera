package app.myspoti.spotify

import app.myspoti.spotify.bridge.Bridge
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull

/** The page's media element as `media.state` reads it. [active]: null when unknown. */
internal data class Media(
    val paused: Boolean,
    val muted: Boolean,
    val level: Double,
    val own: Double,
    val time: Double,
    /** What the page player itself is set to; null when the page did not say. */
    val playerVolume: Double?,
    val active: Boolean?,
    /** An active non-local device, distinct from an empty Connect list; null on older bridges. */
    val remote: Boolean?,
    /** The HTML media element can fail or end while Connect still reports the ad. */
    val ended: Boolean = false,
    val readyState: Int = -1,
    val networkState: Int = -1,
    val error: String? = null,
    /** The element has media keys (1) or not (0), and how often it waited for a key ("waitingforkey"); -1: not said. */
    val keys: Int = -1,
    val keyWaits: Int = -1,
) {
    fun describe() = "paused=$paused muted=$muted volume=$level own=$own t=${"%.1f".format(time)} ready=$readyState net=$networkState error=${error ?: "none"} keys=$keys keyWaits=$keyWaits active=$active remote=$remote"
}

internal suspend fun Bridge.sampleMedia(lastMedia: Media?, requirePauseEvidence: Boolean): Media? {
    val o = call("media.state", timeoutMs = MEDIA_TIMEOUT_MS, quiet = true) as? JsonObject ?: return null
    fun p(k: String) = o[k] as? kotlinx.serialization.json.JsonPrimitive
    val paused = p("paused")?.booleanOrNull
    if (requirePauseEvidence && paused == null) return null
    return Media(
        paused = paused ?: true,
        muted = p("muted")?.booleanOrNull ?: false,
        level = p("level")?.doubleOrNull ?: 1.0,
        own = p("own")?.doubleOrNull ?: 1.0,
        time = p("time")?.doubleOrNull ?: 0.0,
        playerVolume = p("playerVolume")?.doubleOrNull,
        // The device list is read at most every few seconds in the page: what it did not
        // answer this time is what it answered last time.
        active = p("active")?.booleanOrNull ?: lastMedia?.active,
        remote = p("remote")?.booleanOrNull ?: lastMedia?.remote,
        ended = p("ended")?.booleanOrNull == true,
        readyState = p("readyState")?.intOrNull ?: -1,
        networkState = p("networkState")?.intOrNull ?: -1,
        error = p("error")?.contentOrNull?.takeIf { it != "null" },
        keys = p("keys")?.intOrNull ?: -1,
        keyWaits = p("keyWaits")?.intOrNull ?: -1,
    )
}
