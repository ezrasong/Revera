/* SPDX-License-Identifier: GPL-3.0-only */
package app.myspoti.ytmusic

import app.myspoti.api.Album
import app.myspoti.api.AlbumRef
import app.myspoti.api.Artist
import app.myspoti.api.ArtistRef
import app.myspoti.api.Image
import app.myspoti.api.Playlist
import app.myspoti.api.Track
import app.myspoti.ytmusic.YtmParse.Header
import app.myspoti.ytmusic.YtmParse.Item
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject

/** Parses individual InnerTube renderers (list rows, two-row cards, watch-next items, page headers). */
internal object YtmEntityParser {
    val YEAR = Regex("""(19|20)\d{2}""")
    val ALBUM_KINDS = setOf("album", "single", "ep")

    private const val ALBUM = "MUSIC_PAGE_TYPE_ALBUM"
    private const val ARTIST = "MUSIC_PAGE_TYPE_ARTIST"
    private const val CHANNEL = "MUSIC_PAGE_TYPE_USER_CHANNEL"
    private const val PLAYLIST = "MUSIC_PAGE_TYPE_PLAYLIST"
    private const val EPISODE = "MUSIC_VIDEO_TYPE_PODCAST_EPISODE"
    private val NON_ARTIST_LABELS = setOf(
        "song", "video", "single", "album", "ep", "playlist", "podcast", "episode",
        "\u043a\u043e\u043c\u043f\u043e\u0437\u0438\u0446\u0438\u044f", "\u0442\u0440\u0435\u043a", "\u043f\u0435\u0441\u043d\u044f", "\u0432\u0438\u0434\u0435\u043e", "\u0441\u0438\u043d\u0433\u043b", "\u0430\u043b\u044c\u0431\u043e\u043c", "\u043f\u043b\u0435\u0439\u043b\u0438\u0441\u0442", "\u043f\u043e\u0434\u043a\u0430\u0441\u0442", "\u0432\u044b\u043f\u0443\u0441\u043a", "\u044d\u043f\u0438\u0437\u043e\u0434",
    )
    private val STATS_LABEL = Regex(
        """^\d+(?:[.,\s\u00a0]\d+)*(?:\s*[kmb]|(?:\s*(?:\u0442\u044b\u0441|\u043c\u043b\u043d|\u043c\u043b\u0440\u0434)\.?))?\s*(?:views?|plays?|listeners?|subscribers?|monthly audience|\u043f\u0440\u043e\u0441\u043c\u043e\u0442\u0440\S*|\u043f\u0440\u043e\u0441\u043b\u0443\u0448\S*|\u0441\u043b\u0443\u0448\u0430\u0442\u0435\u043b\S*|\u043f\u043e\u0434\u043f\u0438\u0441\u0447\u0438\u043a\S*)$""",
        RegexOption.IGNORE_CASE,
    )
    private val SEPARATOR_LABELS = setOf("•", "·", "|", ",", "&", "/", "—", "-")

    private val HEADER_PRIORITY = mapOf(
        "musicResponsiveHeaderRenderer" to 0,
        "musicDetailHeaderRenderer" to 1,
        "musicImmersiveHeaderRenderer" to 2,
        "musicVisualHeaderRenderer" to 3,
        "musicEditablePlaylistDetailHeaderRenderer" to 4,
    )

    fun uri(kind: String, id: String): String = "${Ytm.PROVIDER}:$kind:$id"

    fun playlistUri(browseId: String): String = uri("playlist", browseId.removePrefix("VL"))

    fun itemKey(item: Item): String = when (item) {
        is Item.Song -> item.track.uri
        is Item.AlbumItem -> item.album.uri
        is Item.ArtistItem -> item.artist.uri
        is Item.PlaylistItem -> item.playlist.uri
    }

    fun artistsIn(rs: List<JsonObject>): List<ArtistRef> = rs.mapNotNull { r ->
        val (id, type) = YtmJsonNav.browseOf(r) ?: return@mapNotNull null
        if (type == ARTIST || type == CHANNEL) ArtistRef(uri("artist", id), r.str("text").orEmpty()) else null
    }

    private fun fallbackArtist(rs: List<JsonObject>): List<ArtistRef> {
        for (r in rs) {
            val text = r.str("text")?.trim().orEmpty()
            if (text.isEmpty() || text in SEPARATOR_LABELS) continue
            if (text.lowercase() in NON_ARTIST_LABELS) continue
            if (YtmJsonNav.lengthMs(text) != null || YEAR.matches(text) || STATS_LABEL.matches(text)) continue
            val browseType = YtmJsonNav.browseOf(r)?.second
            if (browseType == ALBUM || browseType == PLAYLIST) continue
            return listOf(ArtistRef("", text))
        }
        return emptyList()
    }

    fun albumIn(rs: List<JsonObject>, images: List<Image> = emptyList()): AlbumRef? = rs.firstNotNullOfOrNull { r ->
        val (id, type) = YtmJsonNav.browseOf(r) ?: return@firstNotNullOfOrNull null
        if (type == ALBUM) AlbumRef(uri("album", id), r.str("text").orEmpty(), images) else null
    }

    fun explicit(o: JsonObject): Boolean = YtmJsonNav.deepAny(o, "musicInlineBadgeRenderer") { b ->
        b.obj("icon")?.str("iconType") == "MUSIC_EXPLICIT_BADGE"
    }

    /** One `musicResponsiveListItemRenderer`: a song, or an album, artist or playlist row (search, library). */
    fun rowWithImages(r: JsonObject, precomputedImages: List<Image>?): Item? {
        val flex = r.arr("flexColumns")?.mapNotNull { it.asObj()?.obj("musicResponsiveListItemFlexColumnRenderer")?.obj("text") }.orEmpty()
        val fixed = r.arr("fixedColumns")?.mapNotNull { it.asObj()?.obj("musicResponsiveListItemFixedColumnRenderer")?.obj("text") }.orEmpty()
        val titleRuns = YtmJsonNav.runs(flex.getOrNull(0))
        val title = titleRuns.firstOrNull()?.str("text") ?: return null
        val rest = if (flex.size <= 1) emptyList() else flex.drop(1).flatMap(YtmJsonNav::runs)
        val imgs = precomputedImages ?: YtmJsonNav.images(r.obj("thumbnail"))
        val watch = YtmJsonNav.watchOf(titleRuns.firstOrNull())
            ?: r.obj("overlay")?.let { YtmJsonNav.deepFirst(it, "playNavigationEndpoint")?.obj("watchEndpoint") }
        val videoId = r.obj("playlistItemData")?.str("videoId") ?: watch?.str("videoId")
        val browse = YtmJsonNav.browseOf(r)
        if (videoId != null && (browse == null || browse.second == null)) {
            if (YtmJsonNav.videoType(watch) == EPISODE) return null
            var length = 0L
            var foundLen = false
            for (f in fixed) {
                val ms = YtmJsonNav.lengthMs(YtmJsonNav.text(f))
                if (ms != null) { length = ms; foundLen = true; break }
            }
            if (!foundLen) {
                for (run in rest) {
                    val ms = YtmJsonNav.lengthMs(run.str("text"))
                    if (ms != null) { length = ms; break }
                }
            }
            val artists = artistsIn(rest).ifEmpty { fallbackArtist(rest) }
            val greyed = r.str("musicItemRendererDisplayPolicy") == "MUSIC_ITEM_RENDERER_DISPLAY_POLICY_GREY_OUT"
            return Item.Song(Track(
                uri("track", videoId), title, length, artists, albumIn(rest, imgs), explicit(r),
                playable = !greyed, uid = r.obj("playlistItemData")?.str("playlistSetVideoId"),
            ))
        }
        val (id, type) = browse ?: return null
        return card(title, id, type, rest, imgs)
    }

    /** One `musicTwoRowItemRenderer`: an album, artist, playlist or song card (carousels, grids). */
    fun twoRowWithImages(c: JsonObject, precomputedImages: List<Image>?): Item? {
        val title = YtmJsonNav.text(c.obj("title")) ?: return null
        val sub = YtmJsonNav.runs(c.obj("subtitle"))
        val imgs = precomputedImages ?: YtmJsonNav.images(c.obj("thumbnailRenderer"))
        val (id, type) = YtmJsonNav.browseOf(c) ?: run {
            val watch = YtmJsonNav.watchOf(c) ?: return null
            val videoId = watch.str("videoId") ?: return null
            if (YtmJsonNav.videoType(watch) == EPISODE) return null
            return Item.Song(Track(uri("track", videoId), title, 0, artistsIn(sub), albumIn(sub, imgs), explicit(c)))
        }
        return card(title, id, type, sub, imgs)
    }

    fun card(title: String, id: String, type: String?, sub: List<JsonObject>, imgs: List<Image>): Item? {
        val words = sub.mapNotNull { it.str("text")?.trim() }.filter { it.isNotEmpty() && it != "•" }
        return when {
            type == ALBUM -> Item.AlbumItem(Album(
                uri("album", id), title, artistsIn(sub), imgs,
                type = words.firstOrNull()?.lowercase()?.takeIf { it in ALBUM_KINDS } ?: "album",
                releaseDate = words.firstOrNull { YEAR.matches(it) }, trackCount = 0,
            ))
            type == ARTIST || type == CHANNEL -> Item.ArtistItem(Artist(uri("artist", id), title, imgs))
            type == PLAYLIST || id.startsWith("VL") -> Item.PlaylistItem(Playlist(
                playlistUri(id), title, description = null,
                owner = words.firstOrNull { !it.equals("Playlist", ignoreCase = true) && YtmJsonNav.countOf(it) == null },
                images = imgs, trackCount = words.firstNotNullOfOrNull(YtmJsonNav::countOf) ?: 0,
            ))
            else -> null
        }
    }

    fun header(answer: JsonElement): Header? {
        var bestPriority = Int.MAX_VALUE
        var h: JsonObject? = null
        fun walk(x: JsonElement?) {
            if (bestPriority == 0) return
            when (x) {
                is JsonObject -> for ((k, v) in x) {
                    if (v is JsonObject) {
                        val p = HEADER_PRIORITY[k]
                        if (p != null && p < bestPriority) {
                            bestPriority = p
                            h = v
                            if (p == 0) return
                        }
                    }
                    walk(v)
                    if (bestPriority == 0) return
                }
                is JsonArray -> for (item in x) {
                    walk(item)
                    if (bestPriority == 0) return
                }
                else -> {}
            }
        }
        walk(answer)
        val found = h ?: return null
        val sub = YtmJsonNav.runs(found.obj("subtitle")) + YtmJsonNav.runs(found.obj("secondSubtitle"))
        val strap = YtmJsonNav.runs(found.obj("straplineTextOne"))
        val desc = found.obj("description")?.let { d ->
            YtmJsonNav.text(d) ?: YtmJsonNav.deepFirst(d, "description") { YtmJsonNav.text(it) != null }?.let(YtmJsonNav::text)
        }
        return Header(
            YtmJsonNav.text(found.obj("title")),
            sub.mapNotNull { it.str("text")?.trim() }.filter { it.isNotEmpty() && it != "•" },
            artistsIn(strap).ifEmpty { artistsIn(sub) },
            YtmJsonNav.images(found.obj("thumbnail") ?: found.obj("foregroundThumbnail")),
            desc,
        )
    }

    /** A song's own row in its watch-next list (`playlistPanelVideoRenderer`), or null. */
    fun watchNextTrack(videoId: String, answer: JsonElement): Track? {
        val r = YtmJsonNav.deepFirst(answer, "playlistPanelVideoRenderer") { it.str("videoId") == videoId } ?: return null
        return watchNextTrackFromRenderer(videoId, r)
    }

    fun watchNextTrackFromRenderer(videoId: String, r: JsonObject): Track {
        val byline = YtmJsonNav.runs(r.obj("longBylineText"))
        val imgs = YtmJsonNav.images(r.obj("thumbnail"))
        return Track(
            uri("track", videoId), YtmJsonNav.text(r.obj("title")).orEmpty(), YtmJsonNav.lengthMs(YtmJsonNav.text(r.obj("lengthText"))) ?: 0L,
            artistsIn(byline).ifEmpty { fallbackArtist(byline) },
            albumIn(byline, imgs), explicit(r),
        )
    }
}
