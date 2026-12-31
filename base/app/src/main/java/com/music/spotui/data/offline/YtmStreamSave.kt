/* SPDX-License-Identifier: GPL-3.0-only */
package com.music.spotui.data.offline

import android.util.Log
import app.myspoti.extensions.AudioStream
import app.myspoti.extensions.TrackInfo
import app.myspoti.ytmusic.Ytm
import app.myspoti.ytmusic.YtmResolvedStream
import com.music.spotui.data.DataSaver
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.data.preferences.YtmSaveOnPlayPref
import com.music.spotui.data.preferences.isDownloadsEnabled
import com.music.spotui.di.Graph
import com.music.spotui.di.YtmRuntime
import com.music.spotui.extensions.BuiltinAudioSources

/**
 * Caches active playback streams (both YouTube Music session Opus streams and generic extension
 * audio streams) so offline downloads reuse them without re-querying providers, and triggers
 * save-while-playing for any track when [YtmSaveOnPlayPref] is enabled.
 */
object YtmStreamSave {
    private const val TAG = "YtmStreamSave"
    private const val STREAM_TTL_MS = 20 * 60_000L
    private const val MAX_ENTRIES = 64

    private data class Entry<T>(val value: T, val atMs: Long)

    private val lock = Any()
    private val cache = object : LinkedHashMap<String, Entry<YtmResolvedStream>>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Entry<YtmResolvedStream>>?): Boolean =
            size > MAX_ENTRIES
    }
    private val playingStreams = object : LinkedHashMap<String, Entry<AudioStream>>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Entry<AudioStream>>?): Boolean =
            size > MAX_ENTRIES
    }

    fun remember(stream: YtmResolvedStream) {
        synchronized(lock) {
            cache[stream.videoId] = Entry(stream, System.currentTimeMillis())
        }
    }

    fun cached(videoId: String): YtmResolvedStream? {
        if (!Ytm.isVideoId(videoId)) return null
        val now = System.currentTimeMillis()
        synchronized(lock) {
            val entry = cache[videoId] ?: return null
            if (now - entry.atMs > STREAM_TTL_MS) {
                cache.remove(videoId)
                return null
            }
            return entry.value
        }
    }

    fun rememberPlayingStream(trackKey: String, stream: AudioStream) {
        if (trackKey.isBlank() || stream.url.isBlank()) return
        synchronized(lock) {
            playingStreams[trackKey] = Entry(stream, System.currentTimeMillis())
        }
    }

    fun cachedPlayingStream(trackKey: String): AudioStream? {
        if (trackKey.isBlank()) return null
        val now = System.currentTimeMillis()
        synchronized(lock) {
            val entry = playingStreams[trackKey] ?: return null
            if (now - entry.atMs > STREAM_TTL_MS) {
                playingStreams.remove(trackKey)
                return null
            }
            return entry.value
        }
    }

    fun forget(videoId: String) {
        synchronized(lock) {
            cache.remove(videoId)
        }
    }

    fun clear() {
        synchronized(lock) {
            cache.clear()
            playingStreams.clear()
        }
    }

    /** Returns an active cached stream or resolves a fresh one using the current YTM session. */
    suspend fun resolveForDownload(videoId: String, preferOpus: Boolean = true): YtmResolvedStream? {
        cached(videoId)?.takeIf { !preferOpus || it.codec == "OPUS" || it.ext == "webm" }?.let { return it }
        if (!YtmRuntime.signedIn && !YtmRuntime.refreshSession()) return null
        return YtmRuntime.account.streamResolver.resolve(videoId, preferOpus = preferOpus)?.also(::remember)
    }

    /** Called when a direct YTM audio stream is resolved for playback (caches session stream only; buffer saving handles persistence). */
    fun onPlaybackResolved(track: TrackInfo, stream: YtmResolvedStream) {
        remember(stream)
    }

    /** Called when any extension resolves a playable stream (caches stream only; buffer saving handles persistence). */
    fun onExtensionStreamResolved(trackKey: String, track: TrackInfo, stream: AudioStream, ahead: Boolean) {
        if (stream.url.isNotBlank()) rememberPlayingStream(trackKey, stream)
    }

    /** No-op: saving now reads directly from ExoPlayer's active playback buffer ([PlaybackBufferSaver]). */
    fun onAnySongPlaying(song: SongsModel) = Unit
}
