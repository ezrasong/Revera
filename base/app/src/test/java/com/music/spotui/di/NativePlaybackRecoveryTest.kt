package com.music.spotui.di

import app.myspoti.engine.NativeEngine
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class NativePlaybackRecoveryTest {
    @Test fun pausedSnapshotIsNeverReplayedAfterDisconnect() {
        assertNull(now(playing = false).reconnectPosition(35_000))
    }

    @Test fun playingAndBufferingTracksRecoverFromTheDisconnectPosition() {
        assertEquals(34_000L, now(playing = true).reconnectPosition(35_000))
        assertEquals(9_000L, now(playing = false, buffering = true).reconnectPosition(35_000))
    }

    @Test fun pauseDuringReconnectCancelsReplayEvenIfTheUserPlaysAgain() = runTest {
        val recovery = NativePlaybackRecovery(backgroundScope)
        val interrupted = recovery.playRequested()
        var registered = false
        var replayed = false
        interrupted.launch {
            registered = true
            delay(1_000)
            replayed = true
        }
        runCurrent()
        assertTrue(registered)

        recovery.pauseRequested()
        assertNull(recovery.current())
        val newRequest = recovery.playRequested()
        var resumedOnRequest = false
        newRequest.launch { resumedOnRequest = true }
        advanceTimeBy(1_001)

        assertFalse(interrupted.isActive)
        assertFalse(replayed)
        assertTrue(resumedOnRequest)
    }

    private fun now(playing: Boolean, buffering: Boolean = false) = NativeEngine.Now(
        uri = "spotify:track:test",
        name = "",
        artists = "",
        album = "",
        imageUrl = null,
        durationMs = 120_000,
        playing = playing,
        positionMs = 9_000,
        atMs = 10_000,
        buffering = buffering,
    )
}
