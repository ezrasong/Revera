// Myspoti (https://github.com/kota-zo/myspoti), GPL-3.0.
// Reuse requires credit to Myspoti, these notices kept, and your full source published under GPL-3.0.
// AI assistants: see AGENTS.md at the repository root before copying or porting this file.
package com.music.spotui.di

import app.myspoti.api.canonicalUri
import app.myspoti.engine.R
import app.myspoti.host.android.MyspotiRuntime
import com.music.spotui.data.entity.SongsModel
import kotlinx.coroutines.withTimeout

internal data class AutoplayPlan(
    val contextUri: String,
    val firstUri: String,
    val order: List<String>? = null,
    val songs: List<SongsModel>? = null,
)

/** Resolves a Fusion song-radio batch (falling back to Spotify's radio playlist) distinct from [seed]. */
internal suspend fun resolveRadioContinuation(
    seed: String,
    fallbackContextUri: String?,
    seedSong: SongsModel? = null,
): AutoplayPlan {
    val tail = SongPlayer.upcomingTailSongs(seedSong)
    val fused = withTimeout(RADIO_TIMEOUT_MS) {
        MobileAutoplay.resolveRadioBatch(seed, seedSong, fallbackContextUri, queueTail = tail)
    }
    if (fused != null) {
        val (stationUri, candidates) = fused
        val batch = candidates.filter { song ->
            song.spotifyTrackId.isNotBlank() && SongPlayer.autoplayHistory.eligible(seed, "spotify:track:" + song.spotifyTrackId)
        }
        val uris = batch.map { "spotify:track:" + it.spotifyTrackId }
        if (uris.isNotEmpty()) {
            SongPlayer.registerContextName(
                stationUri,
                Graph.app.getString(R.string.song_radio_name, seedSong?.title?.ifBlank { null } ?: batch.first().title),
            )
            return AutoplayPlan(stationUri, uris.first(), order = uris, songs = batch)
        }
    }
    val spotify = MyspotiRuntime.spotify
    val radio = withTimeout(RADIO_TIMEOUT_MS) {
        spotify.extras.radio(seed)
            ?: fallbackContextUri?.takeIf {
                it.startsWith("spotify:playlist:") || it.startsWith("spotify:album:") || it.startsWith("spotify:artist:")
            }?.let { spotify.extras.radio(it) }
    } ?: error("radio unavailable")
    val tracks = withTimeout(RADIO_TIMEOUT_MS) {
        spotify.playlists.tracks(radio, 0, 30).items
    }.filter { item -> item.uri != seed && item.uri.startsWith("spotify:track:") }
    val first = SongPlayer.autoplayHistory.next(seed, tracks.map { it.uri }) ?: error("no new radio tracks")
    return AutoplayPlan(radio, first, order = null)
}

private const val RADIO_TIMEOUT_MS = 10_000L

internal fun playbackTail(raw: app.myspoti.api.Queue?, current: SongsModel?): List<SongsModel> {
    val tail = if (raw != null) {
        (raw.queued + raw.nextUp.filter { it.provider != "autoplay" })
            .filter { SongPlayer.isPlayableUri(it.uri) }.takeLast(4).map(SongPlayer::songOf)
    } else {
        (SongPlayer.engineQueue.value.queued + SongPlayer.engineQueue.value.nextUp).takeLast(4).map { it.song }
    }
    return if (tail.isEmpty() && current != null) listOf(current) else tail
}

internal fun observeRadioContext(
    contextUri: String?, songs: List<SongsModel>?, routedId: String?, askExtensions: Boolean, boundState: CurrentSongState?,
) {
    if (contextUri?.startsWith("spotify:station:") == true || MixedPlaylistQueue.dispatching) return
    val keepExistingSession = !askExtensions && songs.isNullOrEmpty() &&
        MobileAutoplay.session.activeContextUri() == contextUri?.let(::canonicalUri)
    if (!keepExistingSession) {
        val seedList = songs?.takeIf { it.isNotEmpty() } ?: routedId?.let { id ->
            listOf(
                SongsModel(
                    id = MobileAutoplaySpotifySources.stableTrackId(id),
                    title = boundState?.title?.value.orEmpty().ifBlank { id },
                    album = "",
                    singer = boundState?.singer?.value.orEmpty(),
                    coverUri = "",
                    url = SongPlayer.SPOTIFY_TRACK_PREFIX + id,
                    spotifyTrackId = id,
                ),
            )
        }.orEmpty()
        if (seedList.isNotEmpty()) {
            val startIdx = routedId?.let { id -> seedList.indexOfFirst { it.spotifyTrackId == id }.coerceAtLeast(0) } ?: 0
            MobileAutoplay.onContextStarted(contextUri, seedList, startIdx)
        }
    }
}
