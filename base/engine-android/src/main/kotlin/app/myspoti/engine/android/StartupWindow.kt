package app.myspoti.engine.android

import app.myspoti.engine.PlayableMedia

/**
 * One loaded file, one upcoming file and the encrypted starting ranges of the
 * last two tracks. Only the current playback session owns these bytes. Back
 * navigation always uses fresh media metadata, counters and normal licensing.
 */
internal class StartupWindow(
    private val now: () -> Long = System::currentTimeMillis,
    private val create: (PlayableMedia) -> CdnItem,
) {
    private data class Start(val bytes: ByteArray, val expires: Long, val track: String)
    private val recent = LinkedHashMap<String, Start>()
    private var playing: CdnItem? = null
    private var upcoming: CdnItem? = null

    @Synchronized operator fun get(uri: String): CdnItem? = playing?.takeIf { it.uri.toString() == uri }

    @Synchronized fun isUpcoming(item: CdnItem): Boolean = item === upcoming

    @Synchronized fun prepare(media: PlayableMedia): CdnItem? {
        if (media.fileId == playing?.media?.fileId || media.fileId == upcoming?.media?.fileId) return null
        upcoming?.prefetchJob?.cancel()
        return fresh(media).also { upcoming = it }
    }

    @Synchronized fun activate(media: PlayableMedia): CdnItem {
        val prepared = upcoming?.takeIf { it.media.fileId == media.fileId && it.media.expiresAtMs > now() + 60_000 }
        if (prepared == null) upcoming?.prefetchJob?.cancel()
        upcoming = null
        val next = prepared ?: fresh(media)
        recent.remove(media.fileId)
        playing?.let { old ->
            val bytes = old.prefixAt(0)
            if (old.media.fileId == media.fileId) {
                if (bytes != null) next.reusePrefix(bytes)
            } else if (bytes != null && old.media.expiresAtMs > now() + 60_000) {
                recent[old.media.fileId] = Start(bytes, old.media.expiresAtMs, old.media.trackUri)
                if (recent.size > 2) recent.remove(recent.keys.first())
            }
        }
        playing = next
        return next
    }

    private fun fresh(media: PlayableMedia): CdnItem = create(media).also { item ->
        recent[media.fileId]?.takeIf { it.expires > now() + 60_000 && it.track == media.trackUri }
            ?.let { item.reusePrefix(it.bytes) }
    }

    @Synchronized fun clear() {
        upcoming?.prefetchJob?.cancel()
        upcoming = null
        playing = null
        recent.clear()
    }
}
