/* SPDX-License-Identifier: GPL-3.0-only */
package com.music.spotui.di

import app.myspoti.api.NowPlaying
import app.myspoti.api.PlayerState
import app.myspoti.api.Queue
import app.myspoti.spotify.heldSuccessors

/** Keep counting taps from the original row even as the page publishes intermediate songs. */
internal class SkipBurst {
    companion object {
        // The Vivo trace has 114-178 ms between taps, with pauses of at least 372 ms.
        const val WINDOW_MS = 220L
    }

    private var anchor: NowPlaying? = null
    private var rows: List<NowPlaying> = emptyList()
    private var lastTap = 0L
    private var count = 0
    var pending = 0
        private set
    val target get() = rows.getOrNull(count - 1)
    val taps get() = count

    fun continues(now: Long) = count > 0 && now - lastTap in 0..WINDOW_MS

    /** The first tap is immediate. Later taps replace one trailing jump. */
    fun next(now: Long, state: PlayerState?, queue: Queue?, readyForStep: Boolean): Boolean {
        val first = !continues(now)
        if (first) {
            reset()
            anchor = state?.item ?: queue?.current
        }
        lastTap = now
        count++
        extend(state, queue)
        if (first && readyForStep) return true
        pending++
        return false
    }

    /** A late queue can fill in missing rows only if its current row is identifiable. */
    fun extend(state: PlayerState?, queue: Queue?) {
        val current = state?.item ?: queue?.current ?: return
        val start = anchor ?: return
        if (target != null) return
        val offset = when {
            same(start, current) -> 0
            else -> rows.indices.singleOrNull { same(rows[it], current) }?.plus(1) ?: return
        }
        val verified = queue?.takeIf { it.current?.let { row -> same(row, current) } == true }
        val following = heldSuccessors(current, state?.next, verified?.let { it.queued + it.nextUp }.orEmpty())
        val known = rows.drop(offset)
        if (following.size > known.size && known.indices.all { same(known[it], following[it]) })
            rows = rows.take(offset) + following
    }

    fun destination(duringBreak: Boolean) = target ?: rows.lastOrNull()?.takeIf { duringBreak }
    fun sent() { pending = 0 }
    fun previous(now: Long) {
        if (pending == 0) return
        count--
        pending--
        lastTap = now
    }

    fun reset() {
        rows = emptyList()
        anchor = null
        pending = 0
        count = 0
        lastTap = 0L
    }

    private fun same(left: NowPlaying, right: NowPlaying) = left.uri == right.uri &&
        (left.uid.isNullOrBlank() || right.uid.isNullOrBlank() || left.uid == right.uid)
}
