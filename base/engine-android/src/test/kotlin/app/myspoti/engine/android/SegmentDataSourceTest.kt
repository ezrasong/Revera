package app.myspoti.engine.android

import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSpec
import app.myspoti.engine.Http
import app.myspoti.engine.HttpResponse
import app.myspoti.engine.PlayableMedia
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.ConcurrentLinkedQueue

@androidx.annotation.OptIn(UnstableApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SegmentDataSourceTest {
    private val bytes = ByteArray(16) { it.toByte() }
    private val requests = ConcurrentLinkedQueue<String>()
    private val prefetchStarted = CompletableDeferred<Unit>()
    private val releasePrefetch = CompletableDeferred<Unit>()
    private val item = CdnItem(
        PlayableMedia(
            "test:track", "test-file", 10, "mp4a.40.2", 128_000, listOf("https://cdn.invalid/audio"),
            emptyMap(), 0L..3L, 4L, 1_000,
            listOf(PlayableMedia.Segment(4L..7L, 0L, 1_000L), PlayableMedia.Segment(8L..15L, 1_000L, 2_000L)),
            null, 3_000L, null, Long.MAX_VALUE,
        ),
        object : Http {
            override suspend fun request(request: app.myspoti.engine.HttpRequest): HttpResponse {
                val range = request.headers.getValue("range")
                requests.add(range)
                if (range == "bytes=0-7") {
                    prefetchStarted.complete(Unit)
                    releasePrefetch.await()
                }
                val (start, end) = range.removePrefix("bytes=").split('-').map(String::toInt)
                return HttpResponse(206, mapOf("content-range" to "bytes $start-$end/${bytes.size}"), bytes.copyOfRange(start, end + 1))
            }
        },
        {},
    )

    private fun readAt(position: Long, size: Int): ByteArray {
        val source = SegmentDataSource { item }
        val out = ByteArray(size)
        try {
            source.open(DataSpec.Builder().setUri(item.uri).setPosition(position).setLength(size.toLong()).build())
            var at = 0
            while (at < size) {
                val n = source.read(out, at, size - at)
                check(n > 0) { "unexpected end at $at" }
                at += n
            }
            return out
        } finally {
            source.close()
        }
    }

    @Test fun cold_start_reads_init_and_first_fragment_in_one_request() {
        releasePrefetch.complete(Unit)
        assertArrayEquals(bytes.copyOfRange(0, 8), readAt(0, 8))
        assertEquals(listOf("bytes=0-7"), requests.toList())
    }

    @Test fun warmed_prefix_is_reused_for_a_seek_inside_the_first_fragment() = runBlocking {
        releasePrefetch.complete(Unit)
        item.prefetch()
        assertArrayEquals(byteArrayOf(5, 6), readAt(5, 2))
        assertEquals(listOf("bytes=0-7"), requests.toList())
    }

    @Test fun a_seek_past_the_startup_prefix_does_not_wait_for_it() = runBlocking {
        val prefetch = async(kotlinx.coroutines.Dispatchers.IO) { item.prefetch() }
        item.prefetchJob = prefetch
        try {
            kotlinx.coroutines.withTimeout(2_000) { prefetchStarted.await() }
            val seek = async(kotlinx.coroutines.Dispatchers.IO) { readAt(8, 2) }
            val result = kotlinx.coroutines.withTimeout(2_000) { seek.await() }
            assertArrayEquals(byteArrayOf(8, 9), result)
            assertEquals(listOf("bytes=0-7", "bytes=8-9"), requests.toList())
        } finally {
            releasePrefetch.complete(Unit)
            prefetch.await()
        }
    }

    private fun media(id: String, expiry: Long = Long.MAX_VALUE) = PlayableMedia(
        "test:$id", id, 10, "mp4a.40.2", 128_000, listOf("https://cdn.invalid/audio"),
        emptyMap(), 0L..3L, 4L, 1_000, item.media.segments, null, 3_000L, null, expiry,
    )

    @Test fun backtrackingKeepsTwoStartupRangesAndReusesTheNextPreparation() {
        val window = StartupWindow { CdnItem(it, object : Http {
            override suspend fun request(request: app.myspoti.engine.HttpRequest): HttpResponse = error("no network")
        }, {}) }
        val start = bytes.copyOf(8)
        window.activate(media("a")).reusePrefix(start)
        val b = checkNotNull(window.prepare(media("b")))
        b.reusePrefix(start)
        assertEquals(b, window.activate(media("b")))
        window.activate(media("c")).reusePrefix(start)
        assertArrayEquals(start, window.activate(media("a")).prefixAt(0))
        window.activate(media("d")).reusePrefix(start)
        assertEquals(null, window.activate(media("b")).prefixAt(0))
        window.clear()
        assertEquals(null, window.activate(media("d")).prefixAt(0))
    }

    @Test fun expiresOldStartsAndRetiresSupersededPreparations() {
        var now = 0L
        val window = StartupWindow({ now }) { CdnItem(it, object : Http {
            override suspend fun request(request: app.myspoti.engine.HttpRequest): HttpResponse = error("no network")
        }, {}) }
        window.activate(media("a", 90_000L)).reusePrefix(bytes.copyOf(8))
        val stale = checkNotNull(window.prepare(media("b")))
        window.activate(media("c"))
        assertEquals(false, window.isUpcoming(stale))
        now = 35_000L
        assertEquals(null, window.activate(media("a")).prefixAt(0))
    }

    @Test fun speculativeFailureLeavesForegroundReadsAvailable() = runBlocking {
        var attempts = 0
        val cold = CdnItem(media("a"), object : Http {
            override suspend fun request(request: app.myspoti.engine.HttpRequest): HttpResponse {
                if (++attempts == 1) throw java.io.IOException("temporary network loss")
                return HttpResponse(206, emptyMap(), bytes.copyOf(8))
            }
        }, {})
        val job = async { cold.prefetchOptional() }
        cold.prefetchJob = job
        job.await()
        assertEquals(null, cold.prefixAt(0))
        val source = SegmentDataSource { cold }
        try {
            source.open(DataSpec.Builder().setUri(cold.uri).setLength(4).build())
            assertEquals(4, source.read(ByteArray(4), 0, 4))
            assertEquals(2, attempts)
        } finally {
            source.close()
        }
    }
}
