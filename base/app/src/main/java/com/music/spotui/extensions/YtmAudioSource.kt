package com.music.spotui.extensions

import app.myspoti.extensions.AudioStream
import app.myspoti.extensions.TrackInfo
import app.myspoti.host.android.AppLog
import app.myspoti.ytmusic.Ytm
import com.music.spotui.data.DataSaver
import com.music.spotui.data.offline.YtmStreamSave
import com.music.spotui.data.preferences.YtmAudioSourcePref
import com.music.spotui.di.YtmRuntime

/**
 * Resolves audio for YouTube Music: first tries a direct HTTP stream using the current YTM
 * session (enabling native ExoPlayer playback, caching, and concurrent save-while-playing),
 * then falls back to the installed provider extension (app-owned web player transport).
 */
object YtmAudioSource {
    suspend fun audio(track: TrackInfo): AudioStream? {
        if (!YtmAudioSourcePref.on || DataSaver.active) return null
        val directVideoId = track.uri
            .takeIf { it.startsWith("ytmusic:track:") }
            ?.removePrefix("ytmusic:track:")
            ?.takeIf(Ytm::isVideoId)
        val info = ProviderExtensions.byKey("ytmusic")
        val fallback = if (directVideoId == null && info != null) {
            ProviderExtensions.audioFrom(info, track)
        } else null
        val videoId = directVideoId ?: fallback?.webVideoId ?: fallback?.recordingId?.takeIf(Ytm::isVideoId)
        if (videoId != null && (YtmRuntime.signedIn || YtmRuntime.refreshSession())) {
            val resolved = runCatching {
                YtmRuntime.account.streamResolver.resolve(videoId, preferOpus = true)
            }.onFailure {
                AppLog.d("ytmusic direct stream failed: ${it.javaClass.simpleName}: ${it.message}")
            }.getOrNull()
            if (resolved != null) {
                AppLog.d("ytm-direct: resolved $videoId -> ${resolved.codec} (${resolved.ext}, itag=${resolved.itag}, auth=${resolved.usedSessionAuth})")
                YtmStreamSave.onPlaybackResolved(track, resolved)
                return AudioStream(
                    url = resolved.url,
                    headers = resolved.headers,
                    mimeType = resolved.mimeType,
                    durationMs = resolved.durationMs.takeIf { it > 0 } ?: track.durationMs,
                    providerId = BuiltinAudioSources.YTM,
                    expiresInMs = 20 * 60_000L,
                    source = if (resolved.usedSessionAuth) "YouTube Music (session)" else "YouTube Music",
                    sampleRate = resolved.sampleRateHz,
                    codec = resolved.codec,
                    recordingId = resolved.videoId,
                    webVideoId = null,
                )
            } else {
                AppLog.d("ytm-direct: no stream for $videoId (falling back to web player)")
            }
        }
        return fallback ?: info?.let { ProviderExtensions.audioFrom(it, track) }
    }
}
