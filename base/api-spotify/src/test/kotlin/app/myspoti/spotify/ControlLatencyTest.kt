package app.myspoti.spotify

import app.myspoti.spotify.bridge.AdSchedule
import app.myspoti.spotify.bridge.Bridge
import app.myspoti.spotify.bridge.BridgeHost
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

class ControlLatencyTest {
    private class FakeHost : BridgeHost {
        override val messages = MutableSharedFlow<String>(extraBufferCapacity = 64)
        val calls = CopyOnWriteArrayList<Triple<String, String, Long>>()
        var now = { 0L }
        var mediaPaused = false
        var deferPreload = false
        var snapshot = "null"
        private val gates = ConcurrentHashMap<String, CompletableDeferred<Unit>>()

        fun block(method: String) {
            gates[method] = CompletableDeferred()
        }

        fun release(method: String) {
            gates.remove(method)?.complete(Unit)
        }

        override suspend fun evaluate(script: String) {
            val m = Regex("""Myspoti\.call\((\d+), "([^"]+)", (.*)\)\.catch""", RegexOption.DOT_MATCHES_ALL).find(script) ?: return
            val method = m.groupValues[2]
            calls += Triple(method, m.groupValues[3], now())
            gates[method]?.await()
            val value = if (method == "player.preloadNext" && deferPreload) "false"
            else if (method == "player.state") snapshot
            else if (method == "media.state") {
                """{"paused":$mediaPaused,"muted":false,"level":1,"own":1,"time":10,"active":true}"""
            } else "null"
            messages.emit("""{"type":"result","id":${m.groupValues[1]},"ok":true,"value":$value}""")
        }

        suspend fun post(json: String) = messages.emit(json)
    }

    private val time = VirtualTime()
    private lateinit var scope: CoroutineScope
    private lateinit var host: FakeHost
    private lateinit var bridge: Bridge
    private lateinit var player: SpotifyPlayer

    @BeforeEach fun up() {
        AdSchedule.clear()
        scope = time.scope
        host = FakeHost()
        host.now = time::now
        bridge = Bridge(host, scope, time::now)
        player = SpotifyPlayer(bridge, scope)
    }

    @AfterEach fun down() {
        AdSchedule.clear()
        scope.cancel()
    }

    private fun track(name: String) =
        """{"kind":"track","uri":"spotify:track:$name","uid":"u$name","name":"$name","durationMs":200000}"""

    private suspend fun playing(positionMs: Long = 10_000, waitForMedia: Boolean = true) {
        host.post("""{"type":"ready"}""")
        time.waitFor("page ready", 1_000) { bridge.ready.value }
        host.post("""{"type":"state","state":{"track":${track("A")},"contextUri":"spotify:playlist:C","previous":${track("P")},"next":${track("B")},"isPaused":false,"isBuffering":false,"positionMs":$positionMs,"timestamp":${time.now()},"restrictions":{}}}""")
        time.waitFor("song state", 1_000) { player.state.value?.item?.uri == "spotify:track:A" }
        if (waitForMedia) time.waitFor("media state", 2_000) { host.calls.any { it.first == "media.state" } }
        delay(20)
    }

    private fun called(method: String) = host.calls.count { it.first == method }

    @Test fun `pause is sent after its fade while the ramp answer is still pending`() = time.test {
        host.block("media.ramp")
        playing()
        val pausing = async { player.pause() }
        delay(SpotifyPlayer.PAUSE_MS + 20)
        assertEquals(1, called("media.ramp"))
        assertEquals(1, called("player.pause"), "pause waited for the ramp answer: ${host.calls.map { it.first }}")
        pausing.await()
        assertEquals(1, called("media.fade"))
        host.release("media.ramp")
    }

    @Test fun nextAndPickDoNotWaitForTheRampReply() = time.test {
        playing()
        host.block("media.ramp")
        val now = time.now()
        player.next()
        player.play("spotify:playlist:C", trackUri = "spotify:track:B")
        assertEquals(2, called("media.ramp"))
        assertEquals(now, host.calls.single { it.first == "player.next" }.third)
        assertEquals(now, host.calls.single { it.first == "player.play" }.third)
        host.release("media.ramp")
    }

    @Test fun previousDoesNotWaitForTheRampReply() = time.test {
        playing(positionMs = 200)
        host.block("media.ramp")
        val now = time.now()
        player.previous()
        assertEquals(now, host.calls.single { it.first == "player.previous" }.third)
        host.release("media.ramp")
    }

    @Test fun newTrackIsAudibleEvenWhenTheSkipReplyIsLate() = time.test {
        playing()
        host.block("player.next")
        val skipping = async { player.next() }
        time.waitFor("skip sent", 100) { called("player.next") == 1 }
        host.post("""{"type":"state","state":{"track":${track("B")},"isPaused":false,"positionMs":0,"timestamp":${time.now()},"restrictions":{}}}""")
        time.waitFor("volume restored", 100) { called("media.volume") == 1 }
        host.release("player.next")
        skipping.await()
    }

    @Test fun `next during a crossfade is sent after its hold while the ramp answer is still pending`() = time.test {
        player.crossfadeSeconds = 6
        playing(positionMs = 195_000)
        time.waitFor("crossfade", 2_000) { called("media.fade") == 1 }
        host.block("media.ramp")
        val skipping = async { player.next() }
        delay(SpotifyPlayer.SKIP_HOLD_MS + 20)
        assertEquals(
            listOf("media.ramp", "media.rise", "player.next"),
            host.calls.filter { it.first in setOf("media.ramp", "media.rise", "player.next") }.map { it.first },
            "next waited for the crossfade ramp answer: ${host.calls.map { it.first }}",
        )
        skipping.await()
        host.release("media.ramp")
    }

    @Test fun `non-crossfade next restores level on track change`() = time.test {
        playing()
        val skipping = async { player.next() }
        skipping.await()
        assertEquals(1, called("media.ramp"))
        assertEquals(1, called("player.next"))
        host.post("""{"type":"state","state":{"track":${track("B")},"contextUri":"spotify:playlist:C","next":null,"isPaused":false,"isBuffering":true,"positionMs":0,"timestamp":${time.now()},"restrictions":{}}}""")
        time.waitFor("level restored on track change", 1_000) { called("media.volume") == 1 }
        assertEquals(0, called("media.rise"))
    }

    @Test fun `non-crossfade next in first 1_5s waits for track change before restoring level`() = time.test {
        playing(positionMs = 500)
        player.next()
        delay(SpotifyPlayer.QUICK_SKIP_RESTORE_DELAY_MS + 40)
        assertEquals(0, called("media.volume"), "volume must not restore while still on track A")
        host.post("""{"type":"state","state":{"track":${track("B")},"contextUri":"spotify:playlist:C","next":null,"isPaused":false,"isBuffering":true,"positionMs":0,"timestamp":${time.now()},"restrictions":{}}}""")
        time.waitFor("level restored on track B", 1_000) { called("media.volume") == 1 }
    }

    @Test fun `non-crossfade skip during active fade restores level`() = time.test {
        player.crossfadeSeconds = 6
        playing(positionMs = 195_000)
        time.waitFor("crossfade", 2_000) { called("media.fade") == 1 }
        player.next() // arms fadeBack while crossfading
        player.next() // second skip with crossfading == false
        host.post("""{"type":"state","state":{"track":${track("B")},"contextUri":"spotify:playlist:C","next":null,"isPaused":false,"isBuffering":true,"positionMs":0,"timestamp":${time.now()},"restrictions":{}}}""")
        time.waitFor("level restored", 1_000) { called("media.volume") >= 1 }
        assertEquals(2, called("player.next"))
    }

    @Test fun `pause keeps its fade when the page answers immediately`() = time.test {
        playing()
        val pausing = async { player.pause() }
        delay(SpotifyPlayer.PAUSE_MS - 20)
        assertEquals(0, called("player.pause"))
        delay(40)
        assertEquals(1, called("player.pause"))
        pausing.await()
    }

    @Test fun `handoff requires paused state and a fresh paused element reading`() = time.test {
        playing()
        player.pause()
        assertEquals(1, called("player.pause"))
        assertEquals(false, player.outputPausedForHandoff(), "pause reply is not a paused state")
        host.post("""{"type":"state","state":{"track":${track("A")},"contextUri":"spotify:playlist:C","isPaused":true,"isBuffering":false,"positionMs":10160,"timestamp":${time.now()},"restrictions":{}}}""")
        time.waitFor("paused state", 1_000) { player.state.value?.isPaused == true }
        assertEquals(false, player.outputPausedForHandoff(), "the element is still playing")
        host.mediaPaused = true
        assertEquals(true, player.outputPausedForHandoff())
    }

    @Test fun `fallback rise keeps its grace after crossfade next song is reported`() = time.test {
        player.crossfadeSeconds = 6
        playing(positionMs = 195_000)
        time.waitFor("crossfade", 2_000) { called("media.fade") == 1 }
        player.next()
        val riseBefore = called("media.rise")
        host.post("""{"type":"state","state":{"track":${track("B")},"contextUri":"spotify:playlist:C","next":null,"isPaused":false,"isBuffering":false,"positionMs":0,"timestamp":${time.now()},"restrictions":{}}}""")
        time.waitFor("next song", 1_000) { player.state.value?.item?.uri == "spotify:track:B" }
        delay(SpotifyPlayer.SWITCH_GRACE_MS - 20)
        assertEquals(riseBefore, called("media.rise"))
        delay(40)
        assertEquals(riseBefore + 1, called("media.rise"))
    }

    @Test fun remoteNextAndPreviousNeverFadeOrReplayLocally() = time.test {
        playing()
        player.remoteControl = true
        player.next()
        player.previous()
        delay(18_000)
        assertEquals(1, called("player.next"))
        assertEquals(1, called("player.previous"))
        assertEquals(0, called("media.ramp"))
        assertEquals(0, called("player.play"))
        assertEquals(0, called("player.seek"))
    }

    @Test fun bothSkipDirectionsDispatchImmediatelyDespiteAHungRamp() = time.test {
        playing()
        host.block("media.ramp")
        val before = time.now()
        player.next()
        assertEquals(before, time.now())
        val next = time.now()
        player.previous()
        assertEquals(next, time.now())
        host.release("media.ramp")
    }

    @Test fun lostPreviousUsesTheKnownPredecessorOnce() = time.test {
        playing(positionMs = 200)
        player.previous()
        delay(SpotifyPlayer.NEXT_LOST_MS + 100)
        assertEquals(1, called("player.previous"))
        assertTrue(host.calls.single { it.first == "player.play" }.second.contains("spotify:track:P"))
    }

    @Test fun remoteTakeoverCancelsPendingPreviousRetry() = time.test {
        playing(positionMs = 200)
        player.previous()
        player.remoteControl = true
        delay(SpotifyPlayer.NEXT_LOST_MS + 100)
        assertEquals(0, called("player.play"))
    }

    @Test fun earlyLookaheadRetriesOnlyIfTheElementWasNotReady() = time.test {
        host.deferPreload = true
        playing(positionMs = 0, waitForMedia = false)
        delay(400)
        assertEquals(1, called("player.preloadNext"))
        host.deferPreload = false
        delay(6_000)
        assertEquals(2, called("player.preloadNext"))
    }

    @Test fun remoteHandoffCancelsLookaheadBeforeDispatch() = time.test {
        playing(positionMs = 0, waitForMedia = false)
        player.remoteControl = true
        delay(3_000)
        assertEquals(0, called("player.preloadNext"))
    }

    @Test fun lostTrackEventIsRecoveredWithoutASecondCommand() = time.test {
        playing()
        player.next()
        host.snapshot = """{"track":${track("B")},"isPaused":false,"positionMs":0,"timestamp":${time.now()},"restrictions":{}}"""
        delay(SpotifyPlayer.NEXT_LOST_MS + 200)
        assertEquals("spotify:track:B", player.state.value?.item?.uri)
        assertEquals(1, called("player.next"))
        assertEquals(0, called("player.play"))
    }

    @Test fun onlyCurrentControlAcceptsAPlayerStart() = time.test {
        playing()
        player.noteUserAction(PlaybackLatency.Control.NEXT)
        player.next()
        assertTrue(host.calls.single { it.first == "player.next" }.second.contains(""""timingId":1"""))
        host.post("""{"type":"audioStart","id":1}""")
        time.waitFor("timing", 100) { player.latency.diagnostics().isNotEmpty() }
        assertEquals("Playback timing web next", player.latency.diagnostics().single().first)
        val timer = PlaybackLatency(time::now)
        timer.begin(PlaybackLatency.Control.NEXT)
        val first = timer.dispatch(PlaybackLatency.Backend.WEB)!!
        delay(40)
        timer.begin(PlaybackLatency.Control.PREVIOUS)
        delay(12)
        val second = timer.dispatch(PlaybackLatency.Backend.NATIVE)!!
        delay(100)
        assertEquals(null, timer.finish(first, PlaybackLatency.Backend.WEB))
        assertEquals(null, timer.finish(second, PlaybackLatency.Backend.WEB))
        assertEquals("Playback timing native previous: dispatch=12 ms, start=112 ms", timer.finish(second, PlaybackLatency.Backend.NATIVE))
        assertEquals(null, timer.finish(second, PlaybackLatency.Backend.NATIVE))
    }

    @Test fun lostPreviousEventDoesNotRestartThePredecessor() = time.test {
        playing(positionMs = 200)
        player.previous()
        host.snapshot = """{"track":${track("P")},"isPaused":false,"positionMs":0,"timestamp":${time.now()},"restrictions":{}}"""
        delay(SpotifyPlayer.NEXT_LOST_MS + 100)
        assertEquals("spotify:track:P", player.state.value?.item?.uri)
        assertEquals(1, called("player.previous"))
        assertEquals(0, called("player.play"))
    }

    private suspend fun pausedAt(name: String, position: Long) {
        host.post("""{"type":"ready"}""")
        time.waitFor("page ready", 1_000) { bridge.ready.value }
        host.post("""{"type":"state","state":{"track":${track(name)},"next":${track("C")},"isPaused":true,"positionMs":$position,"timestamp":${time.now()},"restrictions":{}}}""")
        time.waitFor("paused selection", 1_000) { player.state.value?.isPaused == true }
    }

    private val bookmark = ResumePoint("spotify:track:A", "spotify:playlist:C", 42_000, 200_000)

    @Test fun samePausedTrackResumesOnceWithoutReplacingTheQueue() = time.test {
        pausedAt("A", 42_000)
        player.resumeAt(bookmark)
        delay(500)
        assertEquals(1, called("player.resume"))
        assertEquals(0, called("player.play"))
        assertEquals(0, called("player.next"))
    }

    @Test fun stalePausedTrackRestoresTheSelectionAtTheSavedPosition() = time.test {
        pausedAt("B", 0)
        player.resumeAt(bookmark)
        delay(500)
        val play = host.calls.single { it.first == "player.play" }.second
        assertTrue("spotify:track:A" in play && "spotify:playlist:C" in play && "42000" in play, play)
        assertEquals(0, called("player.resume"))
        assertEquals(0, called("player.next"))
    }

    @Test fun remoteResumeNeverReplacesTheRemoteQueueWithTheLocalBookmark() = time.test {
        pausedAt("B", 0)
        player.remoteControl = true
        player.resumeAt(bookmark)
        delay(500)
        assertEquals(0, called("player.play"))
        assertEquals(1, called("player.resume"))
    }

    @Test fun pausedSnapshotAtEndIsNotAStallOnStartup() = time.test {
        pausedAt("A", 200_000)
        delay(45_000)
        assertEquals(0, called("player.next") + called("player.play") + called("player.resume"))
    }

    @Test fun coldResumeUsesTheSavedTrackWithoutSeekingToEof() = time.test {
        host.post("""{"type":"ready"}""")
        time.waitFor("page ready", 1_000) { bridge.ready.value }
        val point = ResumePoint("spotify:track:A", "spotify:playlist:C", 200_000, 200_000, "queue")
        assertEquals(0L, point.positionMs)
        player.resumeAt(point)
        val play = host.calls.single { it.first == "player.play" }.second
        assertTrue("spotify:track:A" in play && "spotify:playlist:C" !in play, play)
        assertEquals(0, called("player.resume"))
    }

    @Test fun aStaleEndOffsetCannotTurnResumeIntoNext() = time.test {
        pausedAt("A", 200_000)
        player.resumeAt(ResumePoint("spotify:track:A", "spotify:playlist:C", 198_500, 200_000))
        val play = host.calls.single { it.first == "player.play" }.second
        assertTrue("198500" in play && "spotify:track:A" in play, play)
        assertEquals(0, called("player.resume") + called("player.next"))
    }

    private suspend fun bufferingSkip() {
        playing(waitForMedia = false)
        host.snapshot = """{"track":${track("A")},"contextUri":"spotify:playlist:C","next":${track("B")},"isPaused":false,"isBuffering":true,"positionMs":0,"timestamp":${time.now()},"restrictions":{}}"""
        host.post("""{"type":"state","state":${host.snapshot}}""")
        time.waitFor("old song buffering", 500) { player.state.value?.isBuffering == true }
        player.next()
    }

    @Test fun skipStuckOnOldBufferingTrackChecksBeforeOneEarlyCorrection() = time.test {
        bufferingSkip()
        delay(1_200)
        assertEquals(1, called("player.state"))
        assertTrue("spotify:track:B" in host.calls.single { it.first == "player.play" }.second)
        delay(3_000)
        assertEquals(1, called("player.play"))
    }

    @Test fun delayedFirstTrackIsNotReplayedWhenNextIsAlreadyLoading() = time.test {
        bufferingSkip()
        host.snapshot = """{"track":${track("B")},"isPaused":false,"isBuffering":true,"positionMs":0,"timestamp":${time.now()},"restrictions":{}}"""
        delay(3_000)
        assertEquals("spotify:track:B", player.state.value?.item?.uri)
        assertEquals(0, called("player.play"))
    }

    @Test fun newTapCancelsOldRetryBeforeMergedCommandIsDispatched() = time.test {
        bufferingSkip()
        delay(840)
        player.noteUserAction(PlaybackLatency.Control.NEXT)
        delay(220)
        assertEquals(0, called("player.play"))
    }
}
