/* SPDX-License-Identifier: GPL-3.0-only */
package com.music.spotui.data.offline

import com.music.spotui.data.local.MediaLibrary
import java.util.Locale
import kotlin.math.abs

/**
 * Checks whether a track is already saved on disk — either in [OfflineStore.tracks] (exact
 * `trackId` or normalized title + primary artist + close duration across YTM/Spotify keys)
 * OR in [MediaLibrary] (user-downloaded `.opus`/`.webm`/`.m4a`/`.flac` files in the music folder).
 */
internal fun OfflineStore.findMatching(
    trackId: String,
    title: String = "",
    artist: String = "",
    durationMs: Long = 0L,
): OfflineTrack? {
    if (trackId.isNotBlank()) tracks[trackId]?.let { return it }
    val normTitle = title.trim().lowercase(Locale.ROOT)
    val normArtist = artist.substringBefore(',').trim().lowercase(Locale.ROOT)
    if (normTitle.isBlank() || normArtist.isBlank()) return null
    return tracks.values.firstOrNull { t ->
        t.title.trim().lowercase(Locale.ROOT) == normTitle &&
            t.artist.substringBefore(',').trim().lowercase(Locale.ROOT) == normArtist &&
            (durationMs <= 0L || t.durationMs <= 0L || abs(t.durationMs - durationMs) <= 15_000L)
    }
}

internal fun OfflineStore.isAlreadySaved(
    trackId: String,
    title: String = "",
    artist: String = "",
    durationMs: Long = 0L,
): Boolean {
    if (findMatching(trackId, title, artist, durationMs) != null) return true
    val normTitle = title.trim().lowercase(Locale.ROOT)
    val normArtist = artist.substringBefore(',').trim().lowercase(Locale.ROOT)
    if (normTitle.isBlank() || normArtist.isBlank()) return false
    return runCatching { MediaLibrary.hasMatchingTrack(title, artist, durationMs) }.getOrDefault(false)
}
