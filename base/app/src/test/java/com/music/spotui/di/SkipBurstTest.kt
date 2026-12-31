/* SPDX-License-Identifier: GPL-3.0-only */
package com.music.spotui.di

import app.myspoti.api.ItemKind
import app.myspoti.api.NowPlaying
import app.myspoti.api.Queue
import org.junit.Assert.*
import org.junit.Test

class SkipBurstTest {
    private val burst = SkipBurst()
    private fun song(i: Int) = NowPlaying(ItemKind.TRACK, "spotify:track:$i", "row$i", "Song $i", emptyList(), null, null, 0)
    private fun queue(i: Int, size: Int = 20) = Queue(song(i), emptyList(), (1..size).map { song(i + it) })

    @Test fun vivoTapIntervalsSendTheFirstStepThenOnlyTheFinalRowOfEachBurst() {
        val times = listOf(0,160,275,937,1090,1236,1350,1722,1860,1998,2537,2690,3456,3609,4256,4417,
            5091,5252,5400,5546,6022,6200,6352,6505,6666,6820,6974,7126)
        val sent = mutableListOf<Int>()
        var current = 0
        fun dispatch() {
            current = burst.target?.name?.removePrefix("Song ")?.toInt() ?: error("no row")
            sent.add(current)
            burst.sent()
        }
        for (ms in times) {
            if (!burst.continues(ms.toLong()) && burst.pending > 0) dispatch()
            if (burst.next(ms.toLong(), null, queue(current), true)) dispatch()
        }
        dispatch()
        assertEquals(listOf(1,3,4,7,8,10,11,12,13,14,15,16,17,20,21,28), sent)
    }

    @Test fun lateQueueExtendsOnlyFromAKnownPredecessor() {
        assertTrue(burst.next(100, null, queue(0, 1), true))
        assertFalse(burst.next(254, null, queue(9), true))
        assertNull(burst.target)
        burst.extend(null, queue(1))
        assertEquals(song(2), burst.target)
        burst.previous(280)
        assertEquals(0, burst.pending)
        assertEquals(song(1), burst.target)
    }

    @Test fun adOrMissingQueueCannotCauseUnrelatedJump() {
        burst.next(100, null, queue(0, 1), true)
        burst.next(265, null, null, true)
        assertNull(burst.destination(false))
        assertEquals(song(1), burst.destination(true))
        burst.reset()
        assertNull(burst.destination(true))
        assertTrue(burst.next(290, null, queue(10), true))
        assertEquals(song(11), burst.target)
    }
}
