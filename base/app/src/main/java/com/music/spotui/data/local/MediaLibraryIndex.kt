package com.music.spotui.data.local

import android.net.Uri
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.data.offline.OfflineSongKey
import kotlin.math.abs

internal data class MediaLibraryIndex(
    val source: MediaLibrarySource,
    val tracks: List<LocalTrack>,
    val byTitle: Map<String, List<LocalTrack>>,
    val byCleanTitle: Map<String, List<LocalTrack>>,
    val byCatalogKey: Map<String, LocalTrack>,
    val byUri: Map<String, LocalTrack>,
    val byFileName: Map<String, LocalTrack>,
    val metaByUri: Map<String, MediaLibraryTrackMeta>,
)

internal object MediaLibraryMatcher {
    private const val DURATION_TOLERANCE_MS = 15_000L
    private val bracketKeyRegex = Regex("""\[([A-Za-z0-9_-]{8,64})]""")
    private val artistSplitRegex = Regex("""[,;&]|\b(?:feat\.?|ft\.?|x)\b""", RegexOption.IGNORE_CASE)
    private val noiseParenRegex = Regex(
        """\s*[\(\[](?:(?:feat|ft)\.?\s+[^)\]]+|official\s+(?:music\s+)?(?:video|audio|lyric\s+video|visualizer)|lyric(?:s)?\s+video|explicit|clean|radio\s+edit|(?:\d{4}\s+)?remaster(?:ed)?(?:\s+\d{4})?)[\)\]]""",
        RegexOption.IGNORE_CASE,
    )
    private val trailingFeatRegex = Regex("""\s+(?:feat|ft)\.?\s+.+$""", RegexOption.IGNORE_CASE)

    fun extractCatalogKey(displayName: String): String? =
        bracketKeyRegex.findAll(displayName).lastOrNull()?.groupValues?.get(1)

    fun normalized(value: String): String = value.lowercase().filter(Char::isLetterOrDigit)

    /** Normalizes a title after stripping harmless tags (`feat.`, `Official Video`, `Remaster`, `Explicit`, `Radio Edit`) and an optional `"Artist - "` prefix. */
    fun cleanTitleNormalized(title: String, artist: String = ""): String {
        var t = title.trim()
        val a = artist.trim()
        if (a.isNotEmpty() && t.startsWith("$a - ", ignoreCase = true)) {
            t = t.substring(a.length + 3)
        }
        t = noiseParenRegex.replace(t, "")
        t = trailingFeatRegex.replace(t, "")
        return normalized(t)
    }

    fun primaryArtistNormalized(value: String): String =
        normalized(value.split(artistSplitRegex, limit = 2).firstOrNull().orEmpty())

    fun buildIndex(source: MediaLibrarySource, scan: MediaLibraryScanResult): MediaLibraryIndex {
        val sortedTracks = scan.entries.values.sortedBy { it.title.lowercase() }
        val byUri = sortedTracks.associateBy { it.uri.toString() }
        val byFileName = LinkedHashMap<String, LocalTrack>(sortedTracks.size)
        val byCatalogKey = LinkedHashMap<String, LocalTrack>(sortedTracks.size)
        for (track in sortedTracks) {
            scan.metas[track.uri.toString()]?.displayName?.let { name ->
                byFileName.putIfAbsent(name, track)
                extractCatalogKey(name)?.let { key -> byCatalogKey.putIfAbsent(key, track) }
            }
        }
        val musicTracks = sortedTracks.filterNot { it.speech }
        return MediaLibraryIndex(
            source = source,
            tracks = sortedTracks,
            byTitle = musicTracks.groupBy { normalized(it.title) },
            byCleanTitle = musicTracks.groupBy { cleanTitleNormalized(it.title, it.artist) }.filterKeys { it.isNotBlank() },
            byCatalogKey = byCatalogKey,
            byUri = byUri,
            byFileName = byFileName,
            metaByUri = scan.metas,
        )
    }

    fun imported(
        index: MediaLibraryIndex?,
        managedUris: Set<String>,
        managedNames: Set<String>,
    ): List<LocalTrack> {
        val current = index ?: return emptyList()
        return current.tracks.filter { track ->
            val key = track.uri.toString()
            if (key in managedUris) return@filter false
            val meta = current.metaByUri[key]
            if (meta != null && meta.displayName in managedNames && track.uri.scheme == "file") return@filter false
            true
        }
    }

    fun match(index: MediaLibraryIndex?, song: SongsModel): LocalTrack? {
        val key = OfflineSongKey.of(song)
        if (key.isBlank()) return null
        val current = index ?: return null
        current.byCatalogKey[key]?.let { return it.copy(catalogKey = key) }
        val track = findMatch(current, song.title, song.singer, song.durationMs.toLong(), song.album) ?: return null
        return track.copy(catalogKey = key)
    }

    fun findMatch(
        index: MediaLibraryIndex?,
        title: String,
        artist: String,
        durationMs: Long,
        album: String = "",
    ): LocalTrack? {
        val current = index ?: return null
        val normTitle = normalized(title)
        val cleanTitle = cleanTitleNormalized(title, artist)
        val normArtist = normalized(artist)
        val normPrimaryArtist = primaryArtistNormalized(artist)
        if (normTitle.isBlank() && cleanTitle.isBlank()) return null
        val candidates = current.byTitle[normTitle].orEmpty().ifEmpty {
            if (cleanTitle.isNotBlank()) current.byCleanTitle[cleanTitle].orEmpty() else emptyList()
        }
        if (candidates.isEmpty()) return null
        val filtered = candidates.filter { candidate ->
            val durationOk = durationMs <= 0 || candidate.durationMs <= 0 ||
                abs(candidate.durationMs - durationMs) <= DURATION_TOLERANCE_MS
            val candidateArtist = normalized(candidate.artist)
            val candidatePrimaryArtist = primaryArtistNormalized(candidate.artist)
            val artistOk = normArtist.isBlank() || candidateArtist == normArtist ||
                candidateArtist.contains(normArtist) || normArtist.contains(candidateArtist) ||
                (normPrimaryArtist.isNotBlank() && candidatePrimaryArtist.isNotBlank() && (
                    candidatePrimaryArtist == normPrimaryArtist ||
                        candidatePrimaryArtist.contains(normPrimaryArtist) ||
                        normPrimaryArtist.contains(candidatePrimaryArtist)
                    ))
            durationOk && artistOk
        }
        return filtered.singleOrNull()
            ?: filtered.filter { album.isNotBlank() && normalized(it.album) == normalized(album) }.singleOrNull()
            ?: filtered.firstOrNull()
    }

    fun metaForUri(index: MediaLibraryIndex?, uri: Uri): MediaLibraryTrackMeta? =
        index?.metaByUri?.get(uri.toString())

    fun metaForTrack(
        index: MediaLibraryIndex?,
        title: String,
        artist: String,
        durationMs: Long,
    ): MediaLibraryTrackMeta? {
        val track = findMatch(index, title, artist, durationMs) ?: return null
        return index?.metaByUri?.get(track.uri.toString())
    }
}
