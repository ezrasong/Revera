/* SPDX-License-Identifier: GPL-3.0-only */
package com.music.spotui.data.offline

import com.music.spotui.data.local.MediaLibrary
import com.music.spotui.data.local.MediaLibraryMatcher
import kotlin.math.abs

/**
 * Checks whether a track is already saved on disk — either in [OfflineStore.tracks] (exact
 * `trackId` or normalized title + artist + close duration across YTM/Spotify keys)
 * OR in [MediaLibrary] (user-downloaded `.opus`/`.webm`/`.m4a`/`.flac` files in the music folder).
 */
internal fun OfflineStore.findMatching(
    trackId: String,
    title: String = "",
    artist: String = "",
    durationMs: Long = 0L,
): OfflineTrack? {
    if (trackId.isNotBlank()) tracks[trackId]?.let { return it }
    val normTitle = MediaLibraryMatcher.cleanTitleNormalized(title, artist)
    val normArtist = MediaLibraryMatcher.primaryArtistNormalized(artist)
    if (normTitle.isBlank() || normArtist.isBlank()) return null
    return tracks.values.firstOrNull { t ->
        MediaLibraryMatcher.cleanTitleNormalized(t.title, t.artist) == normTitle &&
            MediaLibraryMatcher.primaryArtistNormalized(t.artist).let { a ->
                a == normArtist || a.contains(normArtist) || normArtist.contains(a)
            } &&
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
    if (MediaLibraryMatcher.normalized(title).isBlank() || MediaLibraryMatcher.primaryArtistNormalized(artist).isBlank()) {
        return false
    }
    return runCatching { MediaLibrary.hasMatchingTrack(title, artist, durationMs) }.getOrDefault(false)
}
