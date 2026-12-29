/* SPDX-License-Identifier: GPL-3.0-only */
package com.music.spotui.di

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AutoplayHistoryTest {
    private val a = "spotify:track:A"
    private val b = "spotify:track:B"
    private val c = "spotify:track:C"

    @Test fun exhaustedRadioDoesNotReplayTheSeedOrPreviousTracks() {
        val history = AutoplayHistory()
        history.heard(a)
        history.heard(b)
        assertNull(history.next(c, listOf(c, b, a, "spotify:episode:E", b)))
        assertEquals(c, history.next(b, listOf(a, b, c)))
        history.clear()
        assertEquals(a, history.next(b, listOf(b, a)))
    }

    @Test fun onlyTheMostRecentDistinctSongsAreExcluded() {
        val history = AutoplayHistory(2)
        listOf(a, b, a, c).forEach(history::heard)
        assertEquals(b, history.next(c, listOf(a, b, c)))
    }

    @Test fun onlyAnActualEndCanStartRadio() {
        fun end(playing: Boolean = true, buffering: Boolean = false, resuming: Boolean = false,
                previous: String = a, position: Long = 199_000, final: Long = 0, same: Boolean = false) =
            reachedQueueEnd(playing, buffering, resuming, previous, a, position, 200_000, final, same)
        assertFalse(end(playing = false))
        assertFalse(end(buffering = true))
        assertFalse(end(resuming = true))
        assertFalse(end(previous = b))
        assertFalse(end(position = 42_000))
        assertTrue(end())
        assertTrue(end(position = 190_000, final = 200_000, same = true))
    }
}
