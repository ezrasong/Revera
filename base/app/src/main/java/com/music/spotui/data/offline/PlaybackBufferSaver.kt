/* SPDX-License-Identifier: GPL-3.0-only */
package com.music.spotui.data.offline

import android.content.Context
import android.net.Uri
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.ContentMetadata
import app.myspoti.extensions.AudioStream
import com.music.spotui.data.DataSaver
import com.music.spotui.data.local.MediaLibrary
import com.music.spotui.data.preferences.DownloadQuality
import com.music.spotui.data.preferences.YtmSaveOnPlayPref
import com.music.spotui.data.preferences.isDownloadsEnabled
import com.music.spotui.di.Graph
import com.music.spotui.di.SongPlayer
import java.io.File
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Saves tracks directly from ExoPlayer's active `SimpleCache` playback buffer (`ext:<trackId>`)
 * once the full audio stream is buffered during playback — ZERO duplicate network downloads.
 */
@OptIn(UnstableApi::class)
object PlaybackBufferSaver {
    private const val TAG = "PlaybackBufferSaver"
    private const val POLL_MS = 500L
    private const val MAX_WATCH_POLLS = 1_200 // 10 minutes
    private const val MIN_AUDIO_BYTES = 10_000L

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val watching = ConcurrentHashMap<String, Job>()
    private val knownLengths = ConcurrentHashMap<String, Long>()

    fun observe(context: Context, uri: Uri, trackId: String, stream: AudioStream?, knownLength: Long = -1L) {
        val cacheKey = "ext:$trackId"
        if (knownLength >= MIN_AUDIO_BYTES) knownLengths[cacheKey] = knownLength
        if (!YtmSaveOnPlayPref.on || stream == null || trackId.isBlank()) return
        val app = context.applicationContext
        if (!isDownloadsEnabled(app) || DataSaver.active) return
        val title = uri.getQueryParameter("title").orEmpty()
        val artist = uri.getQueryParameter("artist").orEmpty()
        val album = uri.getQueryParameter("album").orEmpty()
        val durationMs = uri.getQueryParameter("duration")?.toLongOrNull() ?: stream.durationMs ?: 0L
        val coverUrl = uri.getQueryParameter("cover").orEmpty()
        if (title.isBlank() && artist.isBlank()) return
        if (OfflineStore.isAlreadySaved(trackId, title, artist, durationMs)) {
            Log.d(TAG, "Skip already saved: $title ($trackId)")
            return
        }
        if (OfflineDownloader.requests.containsKey(trackId)) return
        if (watching[trackId]?.isActive == true) return
        Log.i(TAG, "Watching playback buffer for: $title ($trackId, knownLength=$knownLength)")

        val job = scope.launch {
            try {
                val cache = SongPlayer.mediaCache(app)
                var completedTotal = -1L
                for (attempt in 0 until MAX_WATCH_POLLS) {
                    if (!YtmSaveOnPlayPref.on || !isDownloadsEnabled(app)) return@launch
                    if (OfflineStore.isAlreadySaved(trackId, title, artist, durationMs)) return@launch
                    val metaTotal = runCatching {
                        ContentMetadata.getContentLength(cache.getContentMetadata(cacheKey))
                    }.getOrDefault(-1L)
                    val total = if (metaTotal >= MIN_AUDIO_BYTES) metaTotal else (knownLengths[cacheKey] ?: -1L)
                    if (total >= MIN_AUDIO_BYTES) {
                        val cached = runCatching { cache.getCachedBytes(cacheKey, 0L, total) }.getOrDefault(0L)
                        if (cached in 1 until total) {
                            val progress = (cached.toFloat() / total).coerceIn(0f, 0.99f)
                            withContext(Dispatchers.Main) {
                                if (!OfflineStore.isAlreadySaved(trackId, title, artist, durationMs)) {
                                    OfflineStore.status[trackId] = OfflineStatus.Downloading(progress)
                                }
                            }
                        }
                        if (cached >= total) {
                            completedTotal = total
                            break
                        }
                    }
                    delay(POLL_MS)
                }
                if (completedTotal < MIN_AUDIO_BYTES) return@launch
                if (OfflineStore.isAlreadySaved(trackId, title, artist, durationMs)) return@launch
                exportFromCache(app, uri, cacheKey, trackId, title, artist, album, durationMs, coverUrl, stream, completedTotal)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Buffer save failed for $trackId: ${e.message}")
            } finally {
                watching.remove(trackId)
                knownLengths.remove(cacheKey)
                withContext(Dispatchers.Main) {
                    if (OfflineStore.status[trackId] is OfflineStatus.Downloading &&
                        !OfflineDownloader.requests.containsKey(trackId)
                    ) {
                        OfflineStore.status.remove(trackId)
                    }
                }
            }
        }
        watching[trackId] = job
    }

    private suspend fun exportFromCache(
        app: Context,
        uri: Uri,
        cacheKey: String,
        trackId: String,
        title: String,
        artist: String,
        album: String,
        durationMs: Long,
        coverUrl: String,
        stream: AudioStream,
        totalBytes: Long,
    ) {
        val ext = extOf(stream)
        val safTree = OfflineStore.activeSafTreeUri
        val public = safTree != null || OfflineStore.isPublicAudio
        val name = if (public) OfflineDownloadCommit.publicFileName(title, artist, trackId, ext) else "$trackId.$ext"
        val out = if (safTree != null) {
            File(OfflineStore.tmpDir, "$trackId.saf.$ext")
        } else {
            File(OfflineStore.songAudioDir, name)
        }
        if (safTree == null && public) OfflineStore.songAudioDir.mkdirs()

        // Cache-only read: upstream is null so ZERO bytes are ever downloaded again over the network.
        val cacheSource = CacheDataSource.Factory()
            .setCache(SongPlayer.mediaCache(app))
            .setUpstreamDataSourceFactory(null)
            .setCacheKeyFactory { cacheKey }
            .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
            .createDataSource()

        var copied = 0L
        try {
            val spec = DataSpec.Builder().setUri(uri).setPosition(0L).setLength(totalBytes).build()
            cacheSource.open(spec)
            try {
                out.outputStream().use { output ->
                    val buf = ByteArray(64 * 1024)
                    while (copied < totalBytes) {
                        val n = cacheSource.read(buf, 0, minOf(buf.size.toLong(), totalBytes - copied).toInt())
                        if (n <= 0) break
                        output.write(buf, 0, n)
                        copied += n
                    }
                }
            } finally {
                runCatching { cacheSource.close() }
            }
        } catch (e: Exception) {
            out.delete()
            throw e
        }

        if (copied < totalBytes) {
            out.delete()
            Log.w(TAG, "Cache export short for $trackId: $copied/$totalBytes")
            return
        }

        val req = OfflineDownloader.Request(
            trackId = trackId,
            title = title,
            artist = artist,
            album = album,
            albumId = "",
            durationMs = durationMs,
            coverUrl = coverUrl,
        )
        val meta = OfflineDownloadSource.Meta(
            title = title,
            artist = artist,
            album = album,
            albumId = "",
            durationMs = durationMs,
            coverUrl = coverUrl,
            isrc = null,
        )
        val label = stream.source?.takeIf { it.isNotBlank() } ?: "Playback buffer"
        val fetched = OfflineDownloadSource.Fetched(
            provider = "$label ${ext.uppercase(Locale.ROOT)}",
            isrcMatched = true,
            extensionId = stream.providerId ?: "buffer",
            lossy = ext.takeUnless { it == "flac" },
            providerName = label,
        )
        val track = OfflineDownloadCommit.commitStagedFile(
            r = req,
            meta = meta,
            out = out,
            name = name,
            ext = ext,
            file = fetched,
            quality = DownloadQuality.CD,
            safTree = safTree,
            public = public,
        )
        OfflineStore.add(track)
        if (track.public || track.isSaf) MediaLibrary.refresh(Graph.app)
        Log.i(TAG, "Saved straight from playback buffer: $title ($name, $copied bytes)")
    }

    private fun extOf(stream: AudioStream): String {
        val mime = stream.mimeType.orEmpty().lowercase(Locale.ROOT)
        val codec = stream.codec.orEmpty().lowercase(Locale.ROOT)
        return when {
            mime.contains("flac") || codec.contains("flac") -> "flac"
            mime.contains("webm") || codec.contains("opus") -> "webm"
            mime.contains("ogg") -> "ogg"
            mime.contains("mpeg") || mime.contains("mp3") || codec.contains("mp3") -> "mp3"
            else -> "m4a"
        }
    }
}
