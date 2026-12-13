package app.myspoti.host.android

import android.content.ComponentName
import android.support.v4.media.MediaBrowserCompat
import android.support.v4.media.MediaMetadataCompat
import android.support.v4.media.session.MediaControllerCompat
import android.support.v4.media.session.PlaybackStateCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@RunWith(AndroidJUnit4::class)
class PlaybackMediaSessionTest {
    @Test fun publishesTrackChangesAndClearsTheSessionWhenPlaybackEnds() {
        val test = InstrumentationRegistry.getInstrumentation()
        val context = test.targetContext
        fun connect(): MediaBrowserCompat {
            val connected = CountDownLatch(1)
            lateinit var browser: MediaBrowserCompat
            test.runOnMainSync {
                browser = MediaBrowserCompat(context, ComponentName(context, PlaybackService::class.java),
                    object : MediaBrowserCompat.ConnectionCallback() {
                        override fun onConnected() { connected.countDown() }
                    }, null)
                browser.connect()
            }
            assertTrue("media browser connected", connected.await(10, TimeUnit.SECONDS))
            return browser
        }

        val first = connect()
        val token = first.sessionToken
        val controller = MediaControllerCompat(context, token)
        try {
            val info = NowPlayingInfo("first", "First", "Artist", "Album", null, 200_000, 30_000, false)
            test.runOnMainSync { PlaybackService.update(context, info) }
            val metadata = checkNotNull(controller.metadata)
            assertEquals("First", metadata.getString(MediaMetadataCompat.METADATA_KEY_TITLE))
            assertEquals("Artist", metadata.getString(MediaMetadataCompat.METADATA_KEY_ARTIST))
            assertEquals("Album", metadata.getString(MediaMetadataCompat.METADATA_KEY_ALBUM))
            assertEquals(200_000L, metadata.getLong(MediaMetadataCompat.METADATA_KEY_DURATION))
            val playback = checkNotNull(controller.playbackState)
            assertEquals(30_000L, playback.position)
            assertNotNull(controller.sessionActivity)
            val actions = playback.actions
            for (action in listOf(PlaybackStateCompat.ACTION_PLAY_PAUSE, PlaybackStateCompat.ACTION_SEEK_TO,
                PlaybackStateCompat.ACTION_SKIP_TO_NEXT, PlaybackStateCompat.ACTION_SKIP_TO_PREVIOUS)) {
                assertTrue(actions and action != 0L)
            }

            test.runOnMainSync {
                PlaybackService.update(context, info.copy(id = "second", title = "Second", positionMs = 0))
            }
            assertEquals("Second", controller.metadata?.description?.title?.toString())
            assertEquals(0L, controller.playbackState?.position)
            test.runOnMainSync { PlaybackService.end() }
            assertNull(controller.metadata)
            assertEquals(PlaybackStateCompat.STATE_STOPPED, controller.playbackState?.state)
        } finally {
            test.runOnMainSync { first.disconnect() }
            test.waitForIdleSync()
        }

        val recreated = connect()
        try {
            assertNotEquals(token, recreated.sessionToken)
            assertNull(MediaControllerCompat(context, recreated.sessionToken).metadata)
        } finally {
            test.runOnMainSync { recreated.disconnect() }
        }
    }
}
