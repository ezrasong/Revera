package com.music.spotui.data.offline

import com.music.spotui.data.entity.SongsModel
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.nio.file.Files

class YtmDownloadsTest {
    private val video = "a_b-cD12345"
    private val uri = "ytmusic:track:$video"
    private val key = "ytm-$video"
    private fun song(url: String = "catalog:$uri") = SongsModel(1, "Track", "Album", "Artist", "", url, durationMs = 100_000)

    @Test fun ytmKeysRetainTheProviderAndAcceptRealVideoIdCharacters() {
        assertEquals(key, OfflineSongKey.of(song()))
        assertEquals(key, OfflineSongKey.of(song(uri)))
        assertEquals(uri, OfflineSongKey.ytmUri(key))
        assertEquals("spotify123", OfflineSongKey.of(song("spotify:track:spotify123").copy(spotifyTrackId = "spotify123")))
        assertNull(OfflineSongKey.ytmUri(video))
        assertEquals("", OfflineSongKey.of(song("catalog:ytmusic:track:../escape")))
        assertNull(OfflineSongKey.ytmUri("ytm-../escape"))
    }

    @Test fun queuedDownloadsSurviveRestartWithoutAcquiringASpotifyIdentity() {
        val request = OfflineDownloader.Request.of(song())
        assertEquals(key, request.trackId)
        assertEquals(request, OfflineDownloader.Request.fromJson(request.toJson()))
        val track = OfflineTrack.fromJson(JSONObject().put("id", key).put("file", "$key.m4a")
            .put("title", "Track").put("artist", "Artist").put("duration", 100_000))
        val restored = OfflineStore.toSong(OfflineTrack.fromJson(track.toJson()))
        assertEquals("catalog:$uri", restored.url)
        assertEquals("", restored.spotifyTrackId)
        assertEquals(key, OfflineSongKey.of(restored))
    }

    @Test fun offlinePlaybackUsesDownloadedYtmRowsWithoutSendingMissingRowsToSpotify() {
        val rows = listOf(key, "ytm-ABCDEFGHIJK", "ytm-12345678901")
        val available: (String) -> Boolean = { it == key || it == rows.last() }
        assertEquals(listOf(key, rows.last()), LocalPlayPlan.localIds(rows, key, true, true, false, available))
        assertEquals(listOf(key), LocalPlayPlan.localIds(listOf(key), key, true, false, false, available))
        assertNull(LocalPlayPlan.localIds(rows, rows[1], true, true, false, available))
    }

    @Test fun lyricsWithYtmKeysAreRetainedAndUnsafePathsAreRejected() {
        val root = Files.createTempDirectory("ytm-offline").toFile()
        try {
            root.resolve("audio").mkdirs(); root.resolve("audio/$key.m4a").writeText("audio")
            root.resolve("lyrics").mkdirs(); root.resolve("lyrics/$key.json").writeText("{}")
            root.resolve("index.json").writeText("[" + JSONObject().put("id", key).put("file", "$key.m4a") + "]")
            OfflineStore.load(root)
            assertEquals(root.resolve("lyrics/$key.json"), OfflineStore.lyricsFile(key))
            assertTrue(root.resolve("lyrics/$key.json").isFile)
            assertNull(OfflineStore.lyricsFile("../escape"))
        } finally { root.deleteRecursively() }
    }

    @Test fun alreadySavedMatchesAcrossYtmAndSpotifyKeysByMetadata() {
        val root = Files.createTempDirectory("ytm-match").toFile()
        try {
            root.resolve("audio").mkdirs(); root.resolve("audio/$key.webm").writeText("audio")
            root.resolve("index.json").writeText(
                "[" + JSONObject().put("id", key).put("file", "$key.webm")
                    .put("title", "Track Name").put("artist", "Artist One, Artist Two").put("duration", 180_000) + "]"
            )
            OfflineStore.load(root)
            assertTrue(OfflineStore.isAlreadySaved(key))
            assertTrue(OfflineStore.isAlreadySaved("spotifyDifferentId", "track name", "Artist One", 182_000))
            assertFalse(OfflineStore.isAlreadySaved("spotifyDifferentId", "Other Song", "Artist One", 180_000))
            assertFalse(OfflineStore.isAlreadySaved("spotifyDifferentId", "Track Name", "Artist One", 250_000))
        } finally { root.deleteRecursively() }
    }
}
