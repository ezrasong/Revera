/* SPDX-License-Identifier: GPL-3.0-only */
package com.music.spotui.di

/** Only automatic radio choices are filtered. Manual picks, repeat and queued duplicates stay intact. */
internal class AutoplayHistory(private val capacity: Int = 16) {
    private val recent = LinkedHashSet<String>()

    @Synchronized fun heard(uri: String) {
        if (!uri.startsWith("spotify:track:")) return
        recent.remove(uri)
        recent.add(uri)
        if (recent.size > capacity) recent.remove(recent.first())
    }

    @Synchronized fun eligible(seed: String, uri: String): Boolean =
        uri.startsWith("spotify:track:") && uri != seed && uri !in recent

    @Synchronized fun next(seed: String, candidates: List<String>): String? =
        candidates.firstOrNull { eligible(seed, it) }

    @Synchronized fun clear() = recent.clear()
}

/** A paused snapshot at startup, or a queue replacement in the middle of a song, is not an end. */
internal fun reachedQueueEnd(
    wasPlaying: Boolean, buffering: Boolean, requestedPlay: Boolean, previousUri: String,
    seed: String, previousPosition: Long, duration: Long, finalPosition: Long, sameTrack: Boolean,
): Boolean = wasPlaying && !buffering && !requestedPlay && previousUri == seed && duration > 0 &&
    (previousPosition >= duration - 5_000L || (sameTrack && finalPosition >= duration - 2_000L))
