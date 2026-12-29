/* SPDX-License-Identifier: GPL-3.0-only */
package app.myspoti.spotify

/** Local selection captured at the tap, before waiting for a page or engine to start. */
class ResumePoint(val uri: String, context: String?, position: Long, private val duration: Long, provider: String = "") {
    val context = context?.takeUnless {
        it.isBlank() || provider == "autoplay" || provider == "queue" || RepeatRules.isStation(it)
    } ?: uri
    val track = uri.takeUnless { it == this.context }
    val positionMs = position.takeIf { it >= 0 && (duration <= 0 || it < duration) } ?: 0L

    fun needsRestore(loaded: String?, position: Long, paused: Boolean): Boolean =
        loaded == null || (paused && (loaded != uri || (duration > 0 && position >= duration) ||
            kotlin.math.abs(positionMs - position) > 3_000))
}
