package app.myspoti.spotify

import app.myspoti.spotify.bridge.AdSchedule
import app.myspoti.spotify.bridge.Bridge
import app.myspoti.spotify.bridge.BridgeHost
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

/**
 * The page's state push that ends an ad break never arrives (dropped on the way): the screen must
 * not stay on "Advertisement" through the song that plays.
 */
class AdFlagTest {
    private class FakeHost : BridgeHost {
        override val messages = MutableSharedFlow<String>(extraBufferCapacity = 64)
        /** What the page answers to "player.state": the song it really plays. */
        @Volatile var pageState = "null"
        var media = "null"
        var resumes = 0
        val plays = mutableListOf<String>()
        override suspend fun evaluate(script: String) {
            val m = Regex("""Myspoti\.call\((\d+), "([^"]+)", (.*)\)\.catch""", RegexOption.DOT_MATCHES_ALL).find(script) ?: return
            val value = when (m.groupValues[2]) {
                "player.state" -> pageState
                "media.state" -> media
                "player.resumeAd" -> { resumes++; "null" }
                "player.play" -> { plays += m.groupValues[3]; "null" }
                else -> "null"
            }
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
        bridge = Bridge(host, scope, time::now)
        player = SpotifyPlayer(bridge, scope)
    }

    @AfterEach fun down() {
        AdSchedule.clear()
        scope.cancel()
    }

    private fun track(name: String) =
        """{"kind":"track","uri":"spotify:track:$name","uid":"u$name","name":"$name","durationMs":200000}"""

    private fun stateOf(item: String) =
        """{"track":$item,"contextUri":"spotify:playlist:C","next":null,"isPaused":false,"isBuffering":false,
            |"positionMs":0,"timestamp":${time.now()},"restrictions":{}}""".trimMargin()

    private val ad = """{"kind":"ad","uri":"spotify:ad:1","name":"ad","durationMs":30000}"""

    private suspend fun waitFor(what: String, ms: Long = 4_000, cond: () -> Boolean) = time.waitFor(what, ms, cond)

    @Test fun `a read that finds nothing playing does not end the break`() = time.test {
        host.post("""{"type":"ready"}""")
        waitFor("page ready") { bridge.ready.value }
        host.post("""{"type":"state","state":${stateOf(track("A"))}}""")
        host.post("""{"type":"state","state":${stateOf(ad)}}""")
        waitFor("ad flag") { player.adPlaying.value }
        // Between the ad and the next song the page can say "nothing plays": the ad stays muted.
        host.pageState = """{"track":null,"contextUri":null,"next":null,"isPaused":true,"isBuffering":false,"positionMs":0,"timestamp":0,"restrictions":{}}"""
        delay(8_000)
        assertEquals(true, player.adPlaying.value, "the break is still on")
    }

    @Test fun `an ad break whose end was never pushed is cleared once the page plays a song`() = time.test {
        host.post("""{"type":"ready"}""")
        waitFor("page ready") { bridge.ready.value }
        host.post("""{"type":"state","state":${stateOf(track("A"))}}""")
        host.post("""{"type":"state","state":${stateOf(ad)}}""")
        waitFor("ad flag") { player.adPlaying.value }
        // The break ends and B plays, but that push is lost: only a read of the page says so.
        host.pageState = stateOf(track("B"))
        waitFor("ad flag cleared", ms = 15_000) { !player.adPlaying.value }
        assertEquals("spotify:track:B", player.state.value?.item?.uri)
    }

    @Test fun frozenLocalAdWithRepeatedReportsRecoversOnce() = time.test {
        var reloads = 0
        player.reloadHost = { reloads++ }
        host.media = """{"paused":false,"active":true,"time":1}"""
        host.pageState = stateOf(ad)
        host.post("""{"type":"ready"}""")
        waitFor("page ready") { bridge.ready.value }
        repeat(30) {
            host.post("""{"type":"state","state":${stateOf(ad)}}""")
            delay(1_000)
        }
        assertEquals(1, reloads)
    }

    @Test fun movingAndRemoteAdsNeverTriggerLocalRecovery() = time.test {
        var reloads = 0
        player.reloadHost = { reloads++ }
        host.pageState = stateOf(ad)
        host.post("""{"type":"ready"}""")
        waitFor("page ready") { bridge.ready.value }
        host.post("""{"type":"state","state":${stateOf(ad)}}""")
        repeat(42) {
            host.media = """{"paused":false,"active":true,"time":$it}"""
            delay(2_000)
        }
        assertEquals(0, reloads)
        player.remoteControl = true
        host.media = """{"paused":true,"active":false,"remote":true,"time":0}"""
        delay(90_000)
        assertEquals(0, reloads)
        host.pageState = stateOf(track("C"))
        waitFor("remote ad end", ms = 12_000) { !player.adPlaying.value }
        assertEquals("spotify:track:C", player.state.value?.item?.uri)
    }

    @Test fun brokenMediaAndEmptyPushRecoverWithoutWaitingForTheMissingAdEnd() = time.test {
        var reloads = 0
        player.reloadHost = { reloads++ }
        host.media = """{"paused":true,"active":true,"time":0,"error":"3:decode"}"""
        host.pageState = stateOf(ad)
        host.post("""{"type":"ready"}""")
        waitFor("page ready") { bridge.ready.value }
        host.post("""{"type":"state","state":${stateOf(track("A"))}}""")
        host.post("""{"type":"state","state":${stateOf(ad)}}""")
        waitFor("ad flag") { player.adPlaying.value }
        host.post("""{"type":"state","state":${stateOf("null")}}""")
        delay(200)
        assertEquals(true, player.adPlaying.value)
        waitFor("recover broken ad", 4_000) { reloads == 1 }
        delay(4_000)
        assertEquals(1, reloads)
    }

    @Test fun aMissingElementRecoversButAnExplicitPausePreventsRecovery() = time.test {
        var reloads = 0
        player.reloadHost = { reloads++ }
        host.pageState = stateOf(ad)
        host.post("""{"type":"ready"}""")
        waitFor("page ready") { bridge.ready.value }
        host.post("""{"type":"state","state":${stateOf(ad)}}""")
        waitFor("ad flag") { player.adPlaying.value }
        player.pause()
        delay(16_000)
        assertEquals(0, reloads)
        player.resume()
        waitFor("missing audio recovered", 16_000) { reloads == 1 }
    }

    @Test fun transientMediaErrorsDoNotStealTheNextTrack() = time.test {
        var reloads = 0
        player.reloadHost = { reloads++ }
        host.media = """{"paused":true,"active":true,"time":29,"ended":true}"""
        host.post("""{"type":"ready"}""")
        waitFor("page ready") { bridge.ready.value }
        host.post("""{"type":"state","state":${stateOf(ad)}}""")
        waitFor("ad flag") { player.adPlaying.value }
        delay(500)
        host.media = """{"paused":false,"active":true,"time":1}"""
        host.post("""{"type":"state","state":${stateOf(track("B"))}}""")
        delay(3_000)
        assertEquals("spotify:track:B", player.state.value?.item?.uri)
        assertEquals(0, reloads)
    }

    @Test fun brokenFirstAdReplaysTheBareTrackOnlyOnTheReplacementPage() = time.test {
        var reloads = 0
        player.reloadHost = {
            reloads++
            bridge.pageGone()
            host.media = """{"paused":false,"time":1,"active":true}"""
            host.post("""{"type":"ready"}""")
        }
        host.post("""{"type":"ready"}""")
        waitFor("page ready") { bridge.ready.value }
        player.play("spotify:track:first")
        host.media = """{"paused":true,"active":true,"time":0,"error":"2:network"}"""
        host.post("""{"type":"state","state":${stateOf(ad)}}""")
        waitFor("first track restored", 5_000) { host.plays.size == 2 }
        assertEquals(1, reloads)
        assertEquals(host.plays.first(), host.plays.last())
        host.post("""{"type":"state","state":${stateOf(track("first"))}}""")
        delay(2_000)
        assertEquals(2, host.plays.size)
    }

    @Test fun aPausedLocalBreakGetsOneResumeBeforeReload() = time.test {
        var reloads = 0
        player.reloadHost = { reloads++ }
        host.media = """{"paused":true,"active":true,"time":1}"""
        host.pageState = stateOf(ad)
        host.post("""{"type":"ready"}""")
        waitFor("page ready") { bridge.ready.value }
        repeat(5) {
            host.post("""{"type":"state","state":${stateOf(ad)}}""")
            delay(1_000)
        }
        assertEquals(1, host.resumes)
        host.media = """{"paused":false,"active":true,"time":2}"""
        host.post("""{"type":"state","state":${stateOf(track("B"))}}""")
        waitFor("break ended") { !player.adPlaying.value }
        assertEquals(0, reloads)
    }

    @Test fun anEndedAdReadsTheNewSongBeforeRestartingThePage() = time.test {
        var reloads = 0
        player.reloadHost = { reloads++ }
        host.media = """{"paused":true,"active":true,"time":30,"error":"network"}"""
        host.pageState = stateOf(track("B"))
        host.post("""{"type":"ready"}""")
        waitFor("page ready") { bridge.ready.value }
        host.post("""{"type":"state","state":${stateOf(ad)}}""")
        waitFor("song recovered", 2_000) { player.state.value?.item?.uri == "spotify:track:B" }
        assertEquals(0, host.resumes)
        assertEquals(0, reloads)
    }

    @Test fun cyclingAdClockRecoversEvenWhileNextIsTapped() = time.test {
        var reloads = 0
        player.reloadHost = { reloads++ }
        host.pageState = stateOf(ad)
        host.post("""{"type":"ready"}""")
        waitFor("page ready") { bridge.ready.value }
        host.post("""{"type":"state","state":${stateOf(track("A"))}}""")
        host.post("""{"type":"state","state":${stateOf(ad)}}""")
        waitFor("ad flag") { player.adPlaying.value }
        repeat(18) {
            host.media = """{"paused":false,"active":true,"time":${it % 3}}"""
            if (it < 8) player.next()
            delay(1_000)
        }
        assertEquals(1, reloads)
        assertEquals(0, host.plays.size)
    }

    @Test fun aSecondStallCanRecoverOnceMusicMadeProgress() {
        val clock = AdProgress()
        assertEquals(false, clock.stalled(0, 1.0))
        assertEquals(true, clock.stalled(8_000, 1.0))
        assertEquals(false, clock.stalled(10_000, 1.0))
        assertEquals(false, clock.stalled(19_000, 1.0))
        clock.reset()
        clock.musicAdvanced()
        assertEquals(false, clock.stalled(20_000, 1.0))
        assertEquals(true, clock.stalled(28_000, 1.0))
    }

    @Test fun aSecondMovingClipStartingAtZeroDoesNotLookStuck() {
        val clock = AdProgress()
        assertEquals(false, clock.stalled(0L, 29.0))
        for (tick in 1..10) assertEquals(false, clock.stalled(tick * 2_000L, (tick - 1) * 2.0))
    }
}
