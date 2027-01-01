package app.myspoti.ytmusic

import app.myspoti.ytmusic.YtmParse.Item
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** The web app's answers, as synthetic fixtures shaped like the recorded ones (no real titles). */
class YtmParseTest {
    companion object {
        fun fixture(name: String): JsonObject =
            Json.parseToJsonElement(YtmParseTest::class.java.getResourceAsStream("/fixtures/$name.json")!!.bufferedReader().readText()).jsonObject
    }

    @Test fun `liked music rows, not the suggestions under them, and the next page's token`() {
        val a = fixture("liked")
        val songs = YtmParse.rows(a).filterIsInstance<Item.Song>().map { it.track }
        assertEquals(listOf("ytmusic:track:vidAAAAAAA1", "ytmusic:track:vidAAAAAAA2"), songs.map { it.uri })
        val one = songs[0]
        assertEquals("Song One", one.name)
        assertEquals(225_000L, one.durationMs)
        assertEquals(listOf("ytmusic:artist:UCartistA000000000000000"), one.artists.map { it.uri })
        assertEquals("ytmusic:album:MPREb_albumX", one.album?.uri)
        assertTrue(one.explicit)
        assertEquals("set1", one.uid)
        assertEquals(3_723_000L, songs[1].durationMs)
        assertNull(songs[1].album)
        assertEquals("TOKEN-PAGE-2", YtmParse.continuation(a))
    }

    @Test fun `playlist excludes doubled recommended rows and their continuation tokens`() {
        val answer = fixture("playlist-with-suggestions")
        val slice = YtmParse.playlistSlice(answer)
        assertEquals(listOf("Song One", "Song Two"), slice.tracks.map { it.name })
        assertNull(slice.continuation)
        // A section-list continuation of an empty playlist may contain only suggestions.
        val suggestions = YtmParse.deep(answer, "musicShelfRenderer").single()
        val continuation = JsonObject(mapOf("continuationContents" to JsonObject(mapOf(
            "sectionListContinuation" to JsonObject(mapOf("contents" to kotlinx.serialization.json.JsonArray(listOf(
                JsonObject(mapOf("musicShelfRenderer" to suggestions))))))))))
        assertTrue(YtmParse.playlistSlice(continuation).tracks.isEmpty())
        assertNull(YtmParse.playlistSlice(continuation).continuation)
    }

    @Test fun `playlist keeps intentional repeated recordings with distinct membership ids`() {
        val row = YtmParse.deep(fixture("liked"), "musicResponsiveListItemRenderer").first()
        val again = JsonObject(row + ("playlistItemData" to JsonObject(mapOf(
            "videoId" to kotlinx.serialization.json.JsonPrimitive("vidAAAAAAA1"),
            "playlistSetVideoId" to kotlinx.serialization.json.JsonPrimitive("another-set-id")))))
        val contents = kotlinx.serialization.json.JsonArray(listOf(row, row, again).map {
            JsonObject(mapOf("musicResponsiveListItemRenderer" to it))
        })
        val answer = JsonObject(mapOf("musicPlaylistShelfRenderer" to JsonObject(mapOf("contents" to contents))))
        assertEquals(listOf("set1", "another-set-id"), YtmParse.playlistSlice(answer).tracks.map { it.uid })
    }

    @Test fun `home preserves shelf title and removes repeated recommendations`() {
        val row = YtmParse.deep(fixture("liked"), "musicResponsiveListItemRenderer").first()
        val wrapped = JsonObject(mapOf("musicResponsiveListItemRenderer" to row))
        val shelf = Json.parseToJsonElement("""{"header":{"musicCarouselShelfBasicHeaderRenderer":{"title":{"runs":[{"text":"Quick picks"}]}}}}""").jsonObject
        val carousel = JsonObject(shelf + ("contents" to kotlinx.serialization.json.JsonArray(listOf(wrapped, wrapped))))
        val result = YtmParse.home(JsonObject(mapOf("musicCarouselShelfRenderer" to carousel))).single()
        assertEquals("Quick picks", result.title)
        assertEquals("Song One", (result.items.single() as Item.Song).track.name)
    }

    @Test
    fun `speed dial keeps server order, all cards and pins on any kind of item`() {
        val shelves = YtmParse.home(fixture("home-speed-dial"))
        assertEquals(2, shelves.size)
        assertFalse(shelves[0].speedDial)
        val dial = shelves[1]
        assertTrue(dial.speedDial)
        assertEquals("Localized server title", dial.title)
        assertEquals(27, dial.items.size)
        assertEquals("Song0", (dial.items[0] as Item.Song).track.name)
        assertEquals("ytmusic:album:MPREb_albumX", (dial.items[1] as Item.AlbumItem).album.uri)
        assertEquals("ytmusic:playlist:LM", (dial.items[2] as Item.PlaylistItem).playlist.uri)
        assertEquals(setOf("ytmusic:album:MPREb_albumX", "ytmusic:playlist:PLroadmix0001"), dial.pinnedUris)
        assertEquals("https://example.invalid/Song0.jpg", dial.artwork["ytmusic:track:vidAAAAAAA1"]!!.single().url)
        assertEquals((shelves[0].items.single() as Item.AlbumItem).album.uri, (dial.items[1] as Item.AlbumItem).album.uri)
    }

    @Test fun `a continuation answer, without podcast episodes`() {
        val more = YtmParse.rows(fixture("liked-more")).filterIsInstance<Item.Song>().map { it.track.uri }
        assertEquals(listOf("ytmusic:track:vidAAAAAAA3"), more)
        assertNull(YtmParse.continuation(fixture("liked-more")))
    }

    @Test fun `the account's playlists, without the new playlist card`() {
        val p = YtmParse.cards(fixture("playlists")).filterIsInstance<Item.PlaylistItem>().map { it.playlist }
        assertEquals(listOf("ytmusic:playlist:LM", "ytmusic:playlist:PLroadmix0001"), p.map { it.uri })
        assertEquals(12, p[1].trackCount)
        assertEquals("Tester", p[1].owner)
        assertTrue(p[1].images.isNotEmpty())
    }

    @Test fun `a search, its top result, songs and videos, albums, playlists`() {
        val items = YtmParse.search(fixture("search"))
        val artist = items.filterIsInstance<Item.ArtistItem>().single().artist
        assertEquals("ytmusic:artist:UCartistA000000000000000", artist.uri)
        assertEquals(listOf("ytmusic:track:vidAAAAAAA1", "ytmusic:track:vidVIDEO001"), items.filterIsInstance<Item.Song>().map { it.track.uri })
        val album = items.filterIsInstance<Item.AlbumItem>().single().album
        assertEquals("ytmusic:album:MPREb_albumX", album.uri)
        assertEquals("2021", album.releaseDate)
        assertEquals("Artist A", album.artists.single().name)
        assertEquals("ytmusic:playlist:PLroadmix0001", items.filterIsInstance<Item.PlaylistItem>().single().playlist.uri)
    }

    @Test fun `an album page, its header and its songs, which take the album and its artist`() {
        val (album, songs) = YtmParse.album("MPREb_albumX", fixture("album"))
        assertEquals("Album X", album.name)
        assertEquals("single", album.type)
        assertEquals("2021", album.releaseDate)
        assertEquals(2, album.trackCount)
        assertEquals(listOf("vidAAAAAAA1", "vidAAAAAAA3"), songs.map { it.uri.substringAfterLast(':') })
        assertTrue(songs.all { it.album?.uri == "ytmusic:album:MPREb_albumX" && it.artists.single().uri == "ytmusic:artist:UCartistA000000000000000" })
        assertEquals(240_000L, songs[1].durationMs)
    }

    @Test fun `an artist page, top songs, releases, related artists`() {
        val p = YtmParse.artist("UCartistA000000000000000", fixture("artist"))
        assertEquals("Artist A", p.artist.name)
        assertEquals("A synthetic artist.", p.about)
        assertEquals(listOf("ytmusic:track:vidAAAAAAA1"), p.songs.map { it.uri })
        assertEquals(listOf("Album X", "Album Y"), p.albums.map { it.name })
        assertEquals(listOf("ytmusic:artist:UCartistB000000000000000"), p.related.map { it.uri })
    }

    @Test fun `a song read from its watch-next list`() {
        val t = YtmParse.watchNextTrack("vidAAAAAAA1", fixture("next"))!!
        assertEquals("Song One", t.name)
        assertEquals(225_000L, t.durationMs)
        assertEquals("ytmusic:album:MPREb_albumX", t.album?.uri)
        assertEquals("Artist A", t.artists.single().name)
        assertNull(YtmParse.watchNextTrack("vidMISSING1", fixture("next")))
    }

    @Test fun `lengths and odd answers`() {
        assertEquals(59_000L, YtmParse.lengthMs("0:59"))
        assertNull(YtmParse.lengthMs("2021"))
        assertNull(YtmParse.lengthMs(null))
        assertTrue(YtmParse.rows(JsonObject(emptyMap())).isEmpty())
        assertFalse(YtmParse.search(JsonObject(emptyMap())).isNotEmpty())
    }

    @Test fun `unlinked fallback skips localized item type labels and separators`() {
        val row = Json.parseToJsonElement(
            """
            {
              "playlistItemData": { "videoId": "vidRU000001" },
              "flexColumns": [
                { "musicResponsiveListItemFlexColumnRenderer": { "text": { "runs": [{ "text": "Песня" }] } } },
                { "musicResponsiveListItemFlexColumnRenderer": { "text": { "runs": [
                  { "text": "Композиция" },
                  { "text": " • " },
                  { "text": "Кино" },
                  { "text": " • " },
                  { "text": "3:45" }
                ] } } }
              ]
            }
            """.trimIndent(),
        ).jsonObject
        val song = (YtmParse.row(row) as Item.Song).track
        assertEquals("Кино", song.artists.single().name)

        val watchNext = Json.parseToJsonElement(
            """
            {
              "playlistPanelVideoRenderer": {
                "videoId": "vidRU000002",
                "title": { "runs": [{ "text": "Песня 2" }] },
                "longBylineText": { "runs": [
                  { "text": "Song" },
                  { "text": " • " },
                  { "text": "Би-2" }
                ] },
                "lengthText": { "runs": [{ "text": "4:01" }] }
              }
            }
            """.trimIndent(),
        ).jsonObject
        val nextTrack = YtmParse.watchNextTrack("vidRU000002", watchNext)!!
        assertEquals("Би-2", nextTrack.artists.single().name)
    }
}
