package app.myspoti.host.android

import android.content.Context
import android.os.Bundle
import android.support.v4.media.MediaBrowserCompat
import kotlin.math.abs

/**
 * A row of the queue the car shows (Android Auto, some lock screens). [id] is all the car hands back
 * on a tap ([PlaybackControls.skipToQueueItem]); [iconUri] a content:// URI, the car loads no web image.
 */
data class QueueEntry(val id: Long, val title: String, val artist: String, val iconUri: String?)

/** Commands from the system (notification buttons, headset, car, lock screen). */
interface PlaybackControls {
    fun play()
    fun pause()
    fun next()
    fun previous()
    fun seekTo(ms: Long)
    fun setLiked(liked: Boolean)
    fun playFromMediaId(mediaId: String)
    fun playFromSearch(query: String, extras: Bundle? = null)
    fun setRemoteVolume(volume: Int)
    fun setShuffle(on: Boolean) {}
    fun startRadio() {}
    fun cycleRepeat() {}
    /** What plays is a podcast episode. */
    val isEpisode: Boolean get() = false
    /** Skips [deltaMs] within the episode; at its end, goes on to the next item. */
    fun skipBy(deltaMs: Long) {}
    /** A row of the car's queue was tapped: [id] is its [QueueEntry.id] (see [PlaybackService.updateQueue]). */
    fun skipToQueueItem(id: Long) {}
    /**
     * True when a pause from the system is the echo of our own Web Player taking the audio focus
     * for a mirrored (unheard) song: not the user's pause, so it must not stop the local player.
     */
    fun ignoreSystemPause(): Boolean = false
    /** Prewarm the player and network stack as soon as Android Auto connects or prepares. */
    fun prepare() {}
}

/** Android Auto / media browser content. */
interface MediaLibrary {
    fun signIn(context: Context): android.content.Intent? = null
    fun artwork(coverUrl: String?): android.net.Uri? = null
    suspend fun children(context: Context, parentId: String): List<MediaBrowserCompat.MediaItem>
    suspend fun search(query: String): List<MediaBrowserCompat.MediaItem>
}
