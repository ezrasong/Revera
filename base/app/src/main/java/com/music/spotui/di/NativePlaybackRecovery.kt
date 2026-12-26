package com.music.spotui.di

import app.myspoti.engine.NativeEngine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel

/** Pending work belongs to the playback request that scheduled it. */
internal class NativePlaybackRecovery(private val scope: CoroutineScope) {
    private var request: CoroutineScope? = newRequest()

    @Synchronized fun current(): CoroutineScope? = request

    @Synchronized fun playRequested(): CoroutineScope {
        request?.cancel()
        return newRequest().also { request = it }
    }

    @Synchronized fun invalidate() {
        if (request != null) playRequested()
    }

    @Synchronized fun pauseRequested() {
        request?.cancel()
        request = null
    }

    private fun newRequest(): CoroutineScope =
        CoroutineScope(scope.coroutineContext + SupervisorJob(scope.coroutineContext[Job]))
}

/** Take the live snapshot at disconnect so an old playing state cannot outlive a pause. */
internal fun NativeEngine.Now.reconnectPosition(nowMs: Long): Long? {
    if ((!playing && !buffering) || !uri.startsWith("spotify:") || durationMs <= 0) return null
    val advanced = if (playing && !buffering) ((nowMs - atMs).coerceAtLeast(0) * speed).toLong() else 0
    return (positionMs + advanced).coerceIn(0, durationMs)
}
