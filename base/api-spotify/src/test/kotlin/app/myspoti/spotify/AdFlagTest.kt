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
        override suspend fun evaluate(script: String) {
            val m = Regex("""Myspoti\.call\((\d+), "([^"]+)", (.*)\)\.catch""", RegexOption.DOT_MATCHES_ALL).find(script) ?: return
            val value = when (m.groupValues[2]) {
                "player.state" -> pageState
                "media.state" -> media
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
}
