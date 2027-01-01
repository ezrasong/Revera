package app.myspoti.host.android

/** What the notification, lock screen, Bluetooth and Android Auto show. */
data class NowPlayingInfo(
    val id: String,
    val title: String,
    val artist: String,
    val album: String,
    val coverUrl: String?,
    val durationMs: Long,
    val positionMs: Long,
    val playing: Boolean,
    val buffering: Boolean = false,
    val liked: Boolean = false,
    val shuffle: Boolean = false,
    val episode: Boolean = false,
    val streamed: Boolean = true,
    val speed: Float = 1f,
    val repeat: Int = 0,
    val radio: Boolean = false,
) {
    /**
     * Audio goes on, or is about to: a song plays or loads, or an ad break runs. An ad is shown
     * "paused" ([playing] false, for the screens) but the page plays it (muted) and the app is busy
     * getting past it: the service keeps the foreground and its locks then, or a break over a
     * minute let Android freeze the app (cached apps freezer, Android 14+) and, on Android 17,
     * silence a player with no foreground service (background audio hardening).
     */
    val makesSound: Boolean get() = playing || buffering || id == AD_ID

    /** Everything but the position: a moving position alone is not a new state. */
    fun sameAs(other: NowPlayingInfo) = sameMetadata(other) && playing == other.playing && buffering == other.buffering &&
        liked == other.liked && shuffle == other.shuffle && repeat == other.repeat && radio == other.radio && episode == other.episode && streamed == other.streamed &&
        kotlin.math.abs(speed - other.speed) < 0.01f

    /** The session's metadata is the same (what it carries with its artwork, sent again only when it changes). */
    fun sameMetadata(other: NowPlayingInfo) = id == other.id && title == other.title && artist == other.artist &&
        album == other.album && coverUrl == other.coverUrl && durationMs == other.durationMs

    /** The notification shows the same (its text, its cover, its play / pause and 15 s buttons): not posted again. */
    fun sameNotification(other: NowPlayingInfo) = title == other.title && artist == other.artist && album == other.album &&
        coverUrl == other.coverUrl && playing == other.playing && liked == other.liked && episode == other.episode

    /**
     * Where the system's extrapolation of [before] (published [elapsedMs] ago) puts the position
     * now is more than [toleranceMs] away from this state's: a seek, a stall caught up, a song
     * shorter than said. Only then is a state that moved only its position published again.
     */
    fun positionJumpedFrom(before: NowPlayingInfo, elapsedMs: Long, toleranceMs: Long = POSITION_JUMP_MS): Boolean {
        val running = before.playing && !before.buffering
        val expected = before.positionMs + if (running) (elapsedMs * before.speed).toLong() else 0L
        return kotlin.math.abs(positionMs - expected) > toleranceMs
    }

    companion object {
        /** The [id] the app gives an ad break (the screens then say "Advertisement"). */
        const val AD_ID = "spotify:ad"
        /** See [positionJumpedFrom]. */
        const val POSITION_JUMP_MS = 2_000L
    }
}
