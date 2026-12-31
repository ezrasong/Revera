/* SPDX-License-Identifier: GPL-3.0-only */
package com.music.spotui.data.offline

import app.myspoti.ytmusic.YtmResolvedStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class YtmStreamSaveTest {
    private fun stream(id: String = "dQw4w9WgXcQ", auth: Boolean = true) = YtmResolvedStream(
        videoId = id,
        url = "https://example.com/$id.m4a",
        headers = mapOf("User-Agent" to "ReveraTest"),
        mimeType = "audio/mp4",
        ext = "m4a",
        bitrate = 129_000,
        sampleRateHz = 44_100,
        durationMs = 210_000L,
        itag = 140,
        usedSessionAuth = auth,
        codec = "AAC",
    )

    @Test fun remembersForgetsAndClearsCachedSessionStreams() {
        YtmStreamSave.clear()
        val s = stream()
        YtmStreamSave.remember(s)
        assertEquals(s, YtmStreamSave.cached(s.videoId))
        assertNull(YtmStreamSave.cached("../bad"))

        YtmStreamSave.forget(s.videoId)
        assertNull(YtmStreamSave.cached(s.videoId))

        YtmStreamSave.remember(s)
        YtmStreamSave.clear()
        assertNull(YtmStreamSave.cached(s.videoId))
    }

    @Test fun remembersAndClearsGenericPlayingStreams() {
        YtmStreamSave.clear()
        val ext = app.myspoti.extensions.AudioStream(
            url = "https://example.com/track.opus",
            headers = mapOf("User-Agent" to "ReveraTest"),
            mimeType = "audio/webm",
            durationMs = 180_000L,
            providerId = "ext.test",
            source = "TestSource",
        )
        YtmStreamSave.rememberPlayingStream("track123", ext)
        assertEquals(ext, YtmStreamSave.cachedPlayingStream("track123"))
        assertNull(YtmStreamSave.cachedPlayingStream(""))
        YtmStreamSave.clear()
        assertNull(YtmStreamSave.cachedPlayingStream("track123"))
    }
}
