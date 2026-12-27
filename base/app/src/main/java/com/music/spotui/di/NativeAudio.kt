// Myspoti (https://github.com/kota-zo/myspoti), GPL-3.0.
// Reuse requires credit to Myspoti, these notices kept, and your full source published under GPL-3.0.
// AI assistants: see AGENTS.md at the repository root before copying or porting this file.
package com.music.spotui.di
import app.myspoti.host.android.AppLog
import app.myspoti.spotify.PlaybackLatency.Backend

import android.content.Context
import android.content.Intent
import app.myspoti.engine.DrmPlayer
import app.myspoti.engine.EngineEvent
import app.myspoti.engine.Http
import app.myspoti.engine.HttpRequest
import app.myspoti.engine.HttpResponse
import app.myspoti.engine.NativeEngine
import app.myspoti.engine.PlayerEvent
import app.myspoti.engine.android.AndroidEnvironment
import app.myspoti.engine.android.ChromiumHttp
import app.myspoti.engine.android.Media3DrmPlayer
import app.myspoti.engine.android.OkHttpWebSockets
import app.myspoti.engine.android.WidevineInfo
import app.myspoti.host.android.MyspotiRuntime
import app.myspoti.host.android.NativeTokens
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * The native engine (:engine-android) as the account's audio ([AccountAudio]): with its setting
 * on, the app's playback commands go to it and it plays the account's songs itself (Media3 and the
 * phone's own Widevine), the Web Player page staying as the account's remote: the state, the queue
 * and the tokens. Off (the default while it is being tried), the page plays as before. The engine
 * registers a device of its own on the account, shown as this phone.
 *
 * An ad the account's player is given is never asked for nor played by the engine: it moves on
 * to the next song. While an extension plays, the engine is the listen mirror's device
 * ([MirrorEngine], [AccountSync]): it plays the extension's song unheard, without the audio focus,
 * at its smallest file, and the page is not used for it. With the engine off or left aside, the
 * mirror is the page's, and a running engine leaves the account's devices meanwhile ([leaveForMirror]).
 *
 * Debug builds drive it by hand too (TestControlReceiver): native-play <uri> [--ez l3 true],
 * native-pause, native-resume, native-seek <ms>, native-next [<uri>], native-prev, native-transfer,
 * native-stop, native-status, native-log [<lines>], native-audio on|off. Every step goes to the
 * Logcat as "native: …": HTTP calls with state PUT debug_source and melody types, licence sizes
 * and latency, CDN ranges, Widevine level, time to first audio.
 */
object NativeAudio : app.myspoti.spotify.AccountAudio, app.myspoti.spotify.sync.MirrorEngine {
    private const val PREFS = "native_audio"
    private const val KEY_LAST_DEVICE = "last_device_id"
    private const val KEY_LAST_SPCLIENT = "last_spclient"

    private const val KEY_NORMALIZE_VOLUME = "normalize_volume"
    private const val KEY_NORMALIZE_LEVEL = "normalize_volume_level"

    /** The setting: the engine plays the account's songs only when explicitly enabled. */
    @Volatile var enabled: Boolean = Graph.app.getSharedPreferences(PREFS, 0).getBoolean("on", false)
        private set

    @Volatile var normalizationLevel: app.myspoti.engine.VolumeLevel? =
        Graph.app.getSharedPreferences(PREFS, 0).let { prefs ->
            if (!prefs.getBoolean(KEY_NORMALIZE_VOLUME, false)) null
            else {
                val stored = prefs.getString(KEY_NORMALIZE_LEVEL, null)
                app.myspoti.engine.VolumeLevel.entries.firstOrNull { it.name == stored }
                    ?: app.myspoti.engine.VolumeLevel.NORMAL
            }
        }
        private set

    @Volatile private var staleDeviceIds: Set<String> = loadInitialStaleIds()

    /** Songs whose radio failed and for which Spotify's own autoplay was asked once (see [started]). */
    private val autoplayFallbackAt = java.util.concurrent.ConcurrentHashMap<String, Long>()

    internal fun invalidateRecovery() {
        invalidatePendingLoad()
        recovery.invalidate()
    }

    private fun loadInitialStaleIds(): Set<String> = runCatching {
        Graph.app.getSharedPreferences(PREFS, 0).getString(KEY_LAST_DEVICE, null)
            ?.takeIf { it.isNotBlank() }?.let { setOf(it) }.orEmpty()
    }.getOrDefault(emptySet())

    private fun rememberDevice(id: String, spclient: String) {
        staleDeviceIds = (staleDeviceIds + id).toList().takeLast(4).toSet()
        runCatching {
            Graph.app.getSharedPreferences(PREFS, 0).edit()
                .putString(KEY_LAST_DEVICE, id)
                .putString(KEY_LAST_SPCLIENT, spclient)
                .apply()
        }
    }

    private fun clearRememberedDevice(id: String) {
        runCatching {
            val prefs = Graph.app.getSharedPreferences(PREFS, 0)
            if (prefs.getString(KEY_LAST_DEVICE, null) == id) {
                prefs.edit().remove(KEY_LAST_DEVICE).remove(KEY_LAST_SPCLIENT).apply()
            }
        }
    }

    private fun deregisterPreviousDevice() {
        val prefs = runCatching { Graph.app.getSharedPreferences(PREFS, 0) }.getOrNull() ?: return
        val oldId = prefs.getString(KEY_LAST_DEVICE, null)?.takeIf { it.isNotBlank() } ?: return
        val oldSpclient = prefs.getString(KEY_LAST_SPCLIENT, null)?.takeIf { it.isNotBlank() } ?: return
        if (oldId == engine?.deviceId) return
        scope.launch {
            runCatching {
                val spotify = MyspotiRuntime.spotify
                spotify.ready.first { it }
                if (oldId == engine?.deviceId) return@runCatching
                val (code1, _) = spotify.http.send(
                    "DELETE",
                    "$oldSpclient/track-playback/v1/devices/$oldId",
                    """{"seq_num":1,"state_ref":null,"sub_state":{},"previous_position":0,"debug_source":"deregister"}""",
                )
                val (code2, _) = spotify.http.send(
                    "DELETE",
                    "$oldSpclient/connect-state/v1/devices/hobs_${oldId.take(35)}",
                )
                log("previous native device taken off -> $code1 / $code2")
                if (code1 in 200..299 || code1 == 404) {
                    clearRememberedDevice(oldId)
                    staleDeviceIds = staleDeviceIds - oldId
                }
            }
        }
    }

    /** Until when the engine is left aside after it could not play: the page plays meanwhile. */
    @Volatile private var asideUntil = 0L

    override val on: Boolean get() = enabled && System.currentTimeMillis() >= asideUntil

    /** The engine could not play ([why]): the page is the player for [ASIDE_MS], then the engine is tried again. */
    private fun setAside(why: String) {
        asideUntil = System.currentTimeMillis() + ASIDE_MS
        log("left aside for ${ASIDE_MS / 60_000} min, the page plays: $why")
        scope.launch { runCatching { stop() } }
    }

    private const val ASIDE_MS = 15 * 60_000L

    /**
     * The page's listen-sync mirror starts (an extension plays, the page plays the song unheard): the engine
     * stops and leaves the account's devices, so the page's play is the page's own. The next play of
     * the account's songs starts it again.
     */
    fun leaveForMirror() {
        notePauseRequested()
        if (engine == null) return
        log("the listen mirror plays on the page: the engine stops until the account's songs play again")
        scope.launch { runCatching { stop() } }
    }

    fun leaveForRemoteDevice(name: String) {
        notePauseRequested()
        if (engine == null) return
        log("playback transferred to $name: the local engine stops")
        scope.launch { runCatching { stop() } }
    }

    fun set(context: Context, value: Boolean) {
        invalidateRecovery()
        enabled = value
        asideUntil = 0L
        context.getSharedPreferences(PREFS, 0).edit().putBoolean("on", value).apply()
        log("the engine plays the account's songs: ${if (value) "on" else "off"}")
        if (!value) {
            notePauseRequested()
            scope.launch { runCatching { stop() } }
        }
    }

    fun setNormalizationLevel(context: Context, level: app.myspoti.engine.VolumeLevel?) {
        normalizationLevel = level
        context.getSharedPreferences(PREFS, 0).edit().apply {
            putBoolean(KEY_NORMALIZE_VOLUME, level != null)
            if (level != null) putString(KEY_NORMALIZE_LEVEL, level.name)
        }.apply()
        player?.refreshVolumeNormalization()
        LocalPlayer.refreshVolumeNormalization()
        if (MyspotiRuntime.isStarted) MyspotiRuntime.spotify.player.setVolumeNormalization(level)
    }

    override val deviceId: String? get() = engine?.deviceId
    override val holdsPlayback: Boolean get() = engine?.now?.value != null

    /**
     * The listen mirror holds the engine ([EngineSyncPage], from its first play to its end), or the
     * engine is muted by it: its songs are the mirror's, not the account's to show or follow.
     */
    @Volatile private var mirrorHolds = false
    override fun mirrorHeld(on: Boolean) { mirrorHolds = on }
    override val mirrors: Boolean get() = engine?.let { mirrorHolds || it.muted } == true

    /**
     * The engine's own playback, live from its player: [app.myspoti.spotify.SpotifyPlayer] shows it
     * over the page's state of it, which comes late and from the account's servers (a resume shown
     * six seconds back, a new song eight seconds in).
     */
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    override val now: kotlinx.coroutines.flow.StateFlow<NativeEngine.Now?> by lazy {
        _current.flatMapLatest { it?.now ?: kotlinx.coroutines.flow.flowOf(null) }
            .stateIn(scope, kotlinx.coroutines.flow.SharingStarted.Eagerly, null)
    }

    /** Hands the engine to the account's player and its device list; once, when the runtime is up. */
    fun attach() {
        val spotify = MyspotiRuntime.spotify
        spotify.player.audio = this
        spotify.player.setVolumeNormalization(normalizationLevel)
        spotify.devices.ownDeviceId = { deviceId }
        spotify.devices.staleOwnDeviceIds = { staleDeviceIds }
        deregisterPreviousDevice()
    }

    /** The engine, started and registered first if it was not (the account's player, or the listen mirror's device). */
    override suspend fun ready(): NativeEngine {
        accountReset?.join()
        return started(Graph.app, forceL3 = false)
    }

    @Volatile private var accountReset: Job? = null

    /** A provider change drops this session without changing the native-player preference. */
    fun resetPlayback() {
        notePauseRequested()
        mirrorHolds = false
        engineObservers?.cancel()
        player?.release()
        accountReset = scope.launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) { stop() }
    }

    private val _current = kotlinx.coroutines.flow.MutableStateFlow<NativeEngine?>(null)
    /** The engine registered on the account now, or null. */
    override val current: kotlinx.coroutines.flow.StateFlow<NativeEngine?> = _current

    private val explicitLoadGeneration = java.util.concurrent.atomic.AtomicLong()
    private fun invalidatePendingLoad() { explicitLoadGeneration.incrementAndGet() }

    override suspend fun play(contextUri: String, trackUri: String?, index: Int?, positionMs: Long?, order: List<String>?, shuffle: Boolean?) {
        val request = recovery.playRequested()
        queuedSteps.set(0)
        stepJob?.cancel()
        val generation = explicitLoadGeneration.incrementAndGet()
        val e = try { ready() } catch (e: kotlinx.coroutines.CancellationException) { throw e }
        catch (e: Exception) {
            if (generation != explicitLoadGeneration.get()) return
            setAside("it did not start (${e.javaClass.simpleName})")
            throw e
        }
        foreground()
        if (!request.isActive) return
        if (generation != explicitLoadGeneration.get() || engine !== e) return
        commandAtMs = System.currentTimeMillis()
        val since = e.clockMs()
        if (trackUri != null && trackUri != contextUri) e.play(contextUri, trackUri, index, order = order?.takeIf { it.isNotEmpty() }, shuffle = shuffle)
        else e.play(contextUri, shuffle = shuffle)
        val expected = trackUri ?: contextUri.takeIf { it.startsWith("spotify:track:") || it.startsWith("spotify:episode:") }
        if (positionMs != null && positionMs > 0 && expected != null && e.awaitLoaded(expected, since, LOAD_WAIT_MS) &&
            generation == explicitLoadGeneration.get() && engine === e && e.now.value?.uri == expected) e.seekTo(positionMs)
    }
    /** Cancel native work before waiting for the app's transport or the server's acknowledgement. */
    fun notePauseRequested() {
        invalidatePendingLoad()
        recovery.pauseRequested()
        lastPauseAt = System.currentTimeMillis()
        queuedSteps.set(0)
        skipWatch?.cancel()
        stepJob?.cancel()
    }

    override suspend fun pause() {
        notePauseRequested()
        engine?.pause()
    }

    override suspend fun resume() {
        val request = recovery.playRequested()
        val e = ready()
        foreground()
        if (!request.isActive || engine !== e) return
        if (e.remoteOwner()) { SongPlayer.nativePlaybackTaken(); return }
        if (e.now.value != null) e.resume() else SongPlayer.playColdResumeFromNative { request.isActive }
    }

    private fun NativeEngine.remoteOwner(): Boolean =
        playsElsewhere.value || (now.value == null && cluster.value?.activeDeviceId?.let { it != deviceId } == true)

    /** The playback service in the foreground before the engine's player asks for the audio (Android refuses it otherwise). */
    private suspend fun foreground() {
        if (app.myspoti.host.android.PlaybackService.isRunning) return
        app.myspoti.host.android.PlaybackService.ensureStarted(Graph.app)
        kotlinx.coroutines.withTimeoutOrNull(FOREGROUND_MS) { while (!app.myspoti.host.android.PlaybackService.isRunning) kotlinx.coroutines.delay(40) }
        kotlinx.coroutines.delay(150)
    }
    private const val FOREGROUND_MS = 2_000L
    private const val LOAD_WAIT_MS = 6_000L
    override suspend fun seek(positionMs: Long) { invalidateRecovery(); queuedSteps.set(0); engine?.seekTo(positionMs) }
    override suspend fun setSpeed(speed: Double) { commandAtMs = System.currentTimeMillis(); ready().setSpeed(speed) }
    override suspend fun next() { recovery.playRequested(); commandAtMs = System.currentTimeMillis(); ready().skipNext() }
    override suspend fun previous() { recovery.playRequested(); commandAtMs = System.currentTimeMillis(); ready().previous() }
    override suspend fun skipTo(item: app.myspoti.api.NowPlaying, contextUri: String?, order: List<String>?, shuffle: Boolean?) {
        val request = recovery.playRequested()
        queuedSteps.set(0)
        stepJob?.cancel()
        val e = runCatching { ready() }.getOrElse { setAside("it did not start (${it.message})"); throw it }
        foreground()
        if (!request.isActive) return
        commandAtMs = System.currentTimeMillis()
        if (item.provider == "queue" || !item.uid.isNullOrBlank()) {
            e.skipTo(item.uri, item.uid)
        } else if (!contextUri.isNullOrBlank() && item.uri != contextUri) {
            e.play(contextUri, item.uri, null, order = order?.takeIf { it.isNotEmpty() }, shuffle = shuffle)
        } else {
            e.play(item.uri, shuffle = shuffle)
        }
    }

    private val queuedSteps = java.util.concurrent.atomic.AtomicInteger(0)
    @Volatile private var stepJob: Job? = null

    private fun forwardQueue(queue: app.myspoti.api.Queue?): NativeEngine.ForwardQueue? {
        val current = queue?.current ?: return null
        fun entry(item: app.myspoti.api.NowPlaying) = NativeEngine.QueueEntry(item.uri, item.uid)
        return NativeEngine.ForwardQueue(entry(current), (queue.queued + queue.nextUp).map(::entry))
    }

    private val drainingSteps = java.util.concurrent.atomic.AtomicBoolean(false)
    internal val skipInFlight: Boolean get() = drainingSteps.get() || queuedSteps.get() != 0

    fun skipNextQueued() {
        recovery.playRequested()
        queuedSteps.incrementAndGet()
        commandAtMs = System.currentTimeMillis()
        drainSteps()
    }

    fun skipPrevQueued() {
        recovery.playRequested()
        queuedSteps.decrementAndGet()
        commandAtMs = System.currentTimeMillis()
        drainSteps()
    }

    private fun drainSteps() {
        if (!drainingSteps.compareAndSet(false, true)) return
        val job = scope.launch(start = kotlinx.coroutines.CoroutineStart.LAZY) {
            // A cold step starts a new queue. Do not apply the old burst to that queue.
            var coldStep = false
            while (isActive && on && !coldStep && recovery.current() != null) {
                // Send a single tap immediately. Only batch taps queued behind a command.
                val delta = queuedSteps.getAndSet(0)
                if (delta == 0) break
                if (engine?.remoteOwner() == true) {
                    SongPlayer.nativePlaybackTaken()
                    break
                }
                if (delta > 0) {
                    val from = engine?.now?.value?.uri
                    if ((!SongPlayer.hasSongAfter() && engine?.hasNoPlayingNext() == true) && startNativeSongRadio(from, engine?.now?.value?.contextUri)) {
                        continue
                    }
                    if (delta > 1) {
                        val jumped = try {
                            withTimeout(STEP_TIMEOUT_MS) {
                                foreground()
                                val e = ready()
                                val player = MyspotiRuntime.spotify.player
                                val sent = e.now.value != null && (
                                    e.jumpForward(delta) { forwardQueue(player.queue.value) } ||
                                        run {
                                            val queue = try {
                                                kotlinx.coroutines.withTimeoutOrNull(800L) { player.readQueue() }
                                            } catch (e: kotlinx.coroutines.CancellationException) {
                                                throw e
                                            } catch (_: Exception) {
                                                null
                                            }
                                            queue != null && engine === e && e.jumpForward(delta) { forwardQueue(queue) }
                                        }
                                    )
                                if (sent) log("next burst: sent one jump for $delta steps")
                                sent
                            }
                        } catch (e: kotlinx.coroutines.TimeoutCancellationException) {
                            log("next burst timed out: ${e.message}")
                            // It may already have reached Spotify; do not send the same burst twice.
                            true
                        } catch (e: kotlinx.coroutines.CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            // The server may have applied the command despite a failed response.
                            log("next burst failed: ${e.message}")
                            true
                        }
                        if (jumped) {
                            watchSkip(from, commandAtMs)
                            continue
                        }
                        log("next burst: no verified target for $delta steps, using normal Next")
                    }
                    repeat(delta) {
                        if (!isActive || coldStep || !on) return@repeat
                        commandAtMs = System.currentTimeMillis()
                        // A step that never answers (the engine hung, a lock held) used to keep
                        // this drain "running" for ever, so every later tap only queued: a skip
                        // that does nothing. Each step is given [STEP_TIMEOUT_MS].
                        runCatching {
                            kotlinx.coroutines.withTimeout(STEP_TIMEOUT_MS) {
                                foreground()
                                val e = ready()
                                val request = recovery.current() ?: return@withTimeout
                                if (engine !== e || e.remoteOwner()) return@withTimeout
                                if (e.now.value != null) e.skipNext() else {
                                    SongPlayer.playColdStepFromNative(forward = true) { request.isActive }
                                    coldStep = true
                                }
                            }
                        }.onFailure { log("skipNext failed or hung: ${it.message}") }
                    }
                    if (!coldStep) watchSkip(from, commandAtMs)
                } else {
                    repeat(-delta) {
                        if (!isActive || coldStep || !on) return@repeat
                        commandAtMs = System.currentTimeMillis()
                        runCatching {
                            withTimeout(STEP_TIMEOUT_MS) {
                                foreground()
                                val e = ready()
                                val request = recovery.current() ?: return@withTimeout
                                if (engine !== e || e.remoteOwner()) return@withTimeout
                                if (e.now.value != null) e.previous() else {
                                    SongPlayer.playColdStepFromNative(forward = false) { request.isActive }
                                    coldStep = true
                                }
                            }
                        }.onFailure { log("previous failed: ${it.message}") }
                    }
                }
            }
            if (coldStep || !on) queuedSteps.set(0)
        }
        stepJob = job
        job.invokeOnCompletion {
            drainingSteps.set(false)
            if (queuedSteps.get() != 0 && recovery.current() != null) drainSteps()
        }
        job.start()
    }

    /** When the user last paused through the engine: a pause after a skip ends the skip's watch. */
    @Volatile private var lastPauseAt = 0L
    private var skipWatch: kotlinx.coroutines.Job? = null

    /**
     * Reported ("I can't skip, it's like playing but it's not playing"): a skip the engine took
     * and did nothing with. [SKIP_WATCH_MS] after the skip, a player still on [from] (or with
     * nothing loaded) is asked to skip again; [SKIP_STEP_MS] later the next song is played by name;
     * and if that does not move it either, the engine is left aside and the page plays the song.
     * Any later command, a pause, or a song with nothing after it ends the watch.
     */
    private var lastNativeRadioSeed = ""
    private var lastNativeRadioAt = 0L

    private fun startNativeSongRadio(seedUri: String?, fallbackContextUri: String? = null): Boolean {
        val seed = seedUri?.takeIf { it.startsWith("spotify:track:") } ?: return false
        if (!com.music.spotui.data.preferences.AutoplayPref.on) return false
        if (com.music.spotui.data.DataSaver.active) return false
        if (SongPlayer.repeatMode.value != LocalRepeat.OFF) return false
        val now = System.currentTimeMillis()
        if (seed == lastNativeRadioSeed && now - lastNativeRadioAt < 8_000L) return true
        lastNativeRadioSeed = seed
        lastNativeRadioAt = now
        val e = engine ?: return false
        val request = recovery.current() ?: return false
        request.launch {
            runCatching {
                fun stillValid() = engine === e && on && com.music.spotui.data.preferences.AutoplayPref.on && lastPauseAt <= now
                if (!stillValid()) return@runCatching
                log("autoplay (native): starting song radio for $seed")
                val radio = kotlinx.coroutines.withTimeout(10_000L) {
                    MyspotiRuntime.spotify.extras.radio(seed)
                        ?: fallbackContextUri?.takeIf {
                            it.startsWith("spotify:playlist:") || it.startsWith("spotify:album:") || it.startsWith("spotify:artist:")
                        }?.let { MyspotiRuntime.spotify.extras.radio(it) }
                } ?: error("radio unavailable")
                if (!stillValid()) return@runCatching
                val tracks = kotlinx.coroutines.withTimeout(10_000L) {
                    MyspotiRuntime.spotify.playlists.tracks(radio, 0, 30).items
                }.filter { item -> item.uri != seed && item.uri.startsWith("spotify:track:") }
                if (!stillValid()) return@runCatching
                val first = tracks.firstOrNull() ?: error("radio returned no next song")
                log("autoplay (native): continuing in song radio -> ${first.uri}")
                e.play(radio, first.uri)
            }.onFailure { t ->
                log("autoplay (native) failed: ${t.javaClass.simpleName}: ${t.message}")
            }
        }
        return true
    }

    private fun watchSkip(from: String?, at: Long) {
        if (from == null) return
        if (!SongPlayer.hasSongAfter()) {
            startNativeSongRadio(from, engine?.now?.value?.contextUri)
            return
        }
        val request = recovery.current() ?: return
        skipWatch?.cancel()
        skipWatch = request.launch {
            kotlinx.coroutines.delay(SKIP_WATCH_MS)
            if (!skipStuck(from, at)) return@launch
            log("skip stuck: ${snapshot()}; asking for the skip again")
            runCatching { kotlinx.coroutines.withTimeout(STEP_TIMEOUT_MS) { ready().skipNext() } }
                .onFailure { log("repeated skip failed or hung: ${it.message}") }
            kotlinx.coroutines.delay(SKIP_STEP_MS)
            if (!skipStuck(from, at)) return@launch
            log("skip stuck still: ${snapshot()}; playing the next song by name")
            SongPlayer.playColdStepFromNative(forward = true) { request.isActive }
            kotlinx.coroutines.delay(SKIP_STEP_MS)
            if (!skipStuck(from, at)) return@launch
            log("skip stuck for good: ${snapshot()}")
            setAside("a skip did not move the engine")
            kotlinx.coroutines.delay(600)
            SongPlayer.playColdStepFromNative(forward = true) { request.isActive }
        }
    }

    private fun skipStuck(from: String, at: Long): Boolean {
        if (!on || commandAtMs != at || skipInFlight || lastPauseAt >= at || mirrors || engine?.waitingForMusic == true || engine?.remoteOwner() == true) return false
        val now = engine?.now?.value ?: return true
        return now.uri == from
    }

    /** What the engine says it plays, for the log of a stuck skip. */
    private fun snapshot(): String {
        val n = engine?.now?.value ?: return "nothing loaded (engine ${if (engine == null) "stopped" else "up"})"
        return "${n.name} playing=${n.playing} buffering=${n.buffering} at ${n.positionMs} ms, reported ${System.currentTimeMillis() - n.atMs} ms ago"
    }

    private const val STEP_TIMEOUT_MS = 8_000L
    private const val SKIP_WATCH_MS = 6_000L
    private const val SKIP_STEP_MS = 5_000L

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val recovery = NativePlaybackRecovery(scope)
    private val lock = Mutex()
    @Volatile private var engine: NativeEngine? = null
    private var engineObservers: Job? = null
    @Volatile private var player: Media3DrmPlayer? = null

    internal fun refreshAudioFocus() { player?.refreshAudioFocus() }
    private var http: ChromiumHttp? = null
    @Volatile private var commandAtMs = 0L
    @Volatile private var lastEvent = ""
    private val ring = ArrayDeque<String>()

    /** Kept independently of Logcat: system UI noise must not erase the engine's last failure. */
    fun diagnosticDetails(): List<Pair<String, String>> =
        listOf(
            "native" to "enabled=$enabled available=$on mirror=$mirrors ${status()}",
            "native state" to snapshot(),
            "native skips" to "inFlight=$skipInFlight queued=${queuedSteps.get()}",
        ) + synchronized(ring) { ring.toList().map { "native event" to it } }

    private fun log(line: String) {
        AppLog.d("native: $line")
        synchronized(ring) {
            ring.addLast("${System.currentTimeMillis() % 100_000_000} $line")
            while (ring.size > 400) ring.removeFirst()
        }
    }

    /** Runs [intent]'s native-* command; returns the short reply the broadcast carries back. */
    fun command(context: Context, cmd: String, intent: Intent): String {
        val arg = intent.getStringExtra("arg")?.trim().orEmpty()
        val app = context.applicationContext
        if (cmd == "native-status") return status()
        if (cmd == "native-audio") { if (arg == "on" || arg == "off") set(app, arg == "on"); return "native audio ${if (enabled) "on" else "off"}${if (enabled && !on) " (left aside, the page plays)" else ""}" }
        if (cmd == "native-log") return synchronized(ring) { ring.toList().takeLast(arg.toIntOrNull()?.coerceIn(1, 400) ?: 60).joinToString("\n") }
        if (!MyspotiRuntime.isStarted) return "error: the app's runtime is not started (open the app once)"
        log("command $cmd ${arg.take(80)}")
        scope.launch {
            runCatching {
                when (cmd) {
                    "native-play" -> {
                        require(arg.startsWith("spotify:")) { "native-play needs a spotify: uri" }
                        val e = started(app, intent.getBooleanExtra("l3", false))
                        commandAtMs = System.currentTimeMillis()
                        e.play(arg)
                    }
                    "native-pause" -> engine?.pause()
                    "native-resume" -> engine?.resume()
                    "native-seek" -> engine?.seekTo(arg.toLongOrNull() ?: error("native-seek needs a position in ms"))
                    "native-next" -> engine?.let { e ->
                        commandAtMs = System.currentTimeMillis()
                        if (arg.startsWith("spotify:")) e.play(arg) else e.skipNext()
                    }
                    "native-prev" -> engine?.previous()
                    "native-transfer" -> started(app, intent.getBooleanExtra("l3", false)).transfer("restore")
                    "native-stop" -> stop()
                    else -> log("unknown command $cmd")
                }
            }.onFailure { log("$cmd failed: ${it.javaClass.simpleName}: ${it.message}") }
        }
        return "sent $cmd"
    }

    private fun status(): String {
        val e = engine
        return "engine=${if (e == null) "stopped" else "device ${e.deviceId.take(8)}… on ${e.spclient.substringAfter("://")}"} " +
            "widevine=${WidevineInfo.summary} http=${http?.status ?: "-"} last=$lastEvent"
    }

    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    private suspend fun started(context: Context, forceL3: Boolean): NativeEngine = lock.withLock {
        engine?.let { return it }
        val startedAt = android.os.SystemClock.elapsedRealtime()
        fun stage(name: String) = log("native init $name: ${android.os.SystemClock.elapsedRealtime() - startedAt} ms")
        val spotify = MyspotiRuntime.spotify
        val config = NativeTokens.config(spotify.http)
        stage("configuration")
        val existingHttp = http
        val chromium = if (existingHttp != null && !existingHttp.status.startsWith("unavailable")) {
            existingHttp
        } else {
            existingHttp?.close()
            ChromiumHttp(context).also { http = it }
        }
        val logged = LoggedHttp(chromium)
        // The native account renderer can be built before LocalPlayer has ever been used.
        withContext(Dispatchers.Main.immediate) { com.music.spotui.data.preferences.EqualizerPref.initialize() }
        val p = Media3DrmPlayer(context, chromium, log = ::log, forceL3 = forceL3,
            relaxAudioFocus = { SongPlayer.relaxCallFocus },
            audioProcessors = arrayOf(EqualizerProcessor()),
            volumeLevel = { normalizationLevel },
        ).also {
            player = it
            it.refreshAudioFocus()
        }
        stage("audio player created")
        val e = NativeEngine(logged, NativeTokens(spotify.http), OkHttpWebSockets(MyspotiRuntime.apiHttp), Observed(p), AndroidEnvironment, config, scope)
        stage("engine created")
        val observers = SupervisorJob(scope.coroutineContext[Job])
        val observerScope = CoroutineScope(scope.coroutineContext + observers)
        engine = e
        engineObservers = observers
        // A pause the player made itself (focus lost, headphones out) becomes a pause command, so
        // the account's state follows and the engine reports it when the push comes back.
        p.onPlayerPause = { why ->
            if (engine === e) {
                log("player paused itself: $why")
                if (!mirrors) notePauseRequested()
                observerScope.launch { runCatching { e.pause() } }
            }
        }
        observerScope.launch {
            e.events.collect { ev ->
                if (engine !== e) return@collect
                val description = if (ev === EngineEvent.Disconnected) "Disconnected" else ev.toString()
                lastEvent = description.take(120)
                log("event $description")
                if (ev is EngineEvent.Failure || ev is EngineEvent.Unauthorized) log("attention: $ev")
                // The player itself failed (the licence refused, the file unreadable): the page takes over.
                if (ev is EngineEvent.Failure && ev.message.startsWith("player:")) setAside(ev.message)
                // Reported (log seen): a skip put an ad next in the account's queue with no song after it
                // the engine can reach ("ad stalled"). It stops there, shows the old song at 0:00 and
                // every skip after that does nothing. The page plays Spotify's ad as it comes and the
                // songs after it: it takes over now, and plays the next song.
                if (ev is EngineEvent.Failure && ev.message.startsWith("ad stalled")) {
                    if (!e.waitingForMusic || e.remoteOwner()) return@collect
                    skipWatch?.cancel()
                    val request = recovery.current()
                    val advance = adStallAdvances(mirrors, LocalPlayer.active.value)
                    setAside(ev.message)
                    if (request != null && advance) {
                        request.launch {
                            // The WebView can take over as soon as the old renderer detaches.
                            _current.first { it !== e }
                            SongPlayer.playColdStepFromNative(forward = true) {
                                request.isActive && engine == null && !LocalPlayer.active.value &&
                                    SongPlayer.chosenRemoteId == null && !MyspotiRuntime.spotify.player.remoteControl
                            }
                        }
                    } else if (request != null) {
                        log("ad stalled on the unheard mirror: the local song goes on, the mirror moves to the page")
                    }
                }
                // The dealer closed: no command reaches the engine any more. Register a fresh one
                // and resume the song from where it stopped; otherwise the app sat on the last
                // song while Spotify reported "paused" (reported after 15 songs on 27/11).
                if (ev is EngineEvent.Disconnected) {
                    val request = recovery.current()?.takeUnless { mirrors }
                    val last = e.now.value
                    val position = last?.reconnectPosition(e.clockMs())
                    scope.launch {
                        if (!dropped(e) || request == null || last == null || position == null) return@launch
                        request.launch reconnect@{
                            kotlinx.coroutines.delay(1_000)
                            if (engine != null || !on || SongPlayer.chosenRemoteId != null) return@reconnect
                            runCatching {
                                log("dealer closed mid-song: reconnecting")
                                val fresh = ready()
                                // Registration returns the account's active device. Never claim it on reconnect.
                                if (!request.isActive || engine !== fresh || fresh.remoteOwner() || fresh.now.value != null ||
                                    app.myspoti.host.android.PhoneCall.busy || SongPlayer.chosenRemoteId != null) return@reconnect
                                val since = fresh.clockMs()
                                val context = last.contextUri?.takeIf { it.isNotBlank() && it != last.uri }
                                if (context != null) fresh.play(context, last.uri) else fresh.play(last.uri)
                                if (position > 0 && fresh.awaitLoaded(last.uri, since, LOAD_WAIT_MS)) fresh.seekTo(position)
                            }.onFailure {
                                if (it is kotlinx.coroutines.CancellationException) throw it
                                log("resume after a dealer drop failed: ${it.message}")
                            }
                        }
                    }
                }
                if (ev is EngineEvent.PlaybackTaken && !mirrors && e.playsElsewhere.value) {
                    // A Connect handoff ends all work belonging to the old local session.
                    notePauseRequested()
                    SongPlayer.nativePlaybackTaken()
                }
                if (ev is EngineEvent.ContextEnded && com.music.spotui.data.preferences.AutoplayPref.on) {
                    val request = recovery.current() ?: return@collect
                    val seed = ev.uri
                    request.launch {
                        runCatching {
                            // The song comes with the event: a dealer frame at the end of the
                            // context can clear "now" before this runs (another device taking
                            // playback), which used to skip autoplay and leave the app on its
                            // last song. Only a different song already playing here cancels it.
                            val endedAt = System.currentTimeMillis()
                            fun stillOnEndedSong(): Boolean {
                                if (engine !== e || lastPauseAt > endedAt) return false
                                val cur = e.now.value ?: return true
                                return cur.uri == seed || !cur.playing
                            }
                            log("autoplay: ContextEnded for $seed (cur=${e.now.value?.uri}, playing=${e.now.value?.playing})")
                            if (!stillOnEndedSong()) return@runCatching
                            val ctxUri = ev.contextUri ?: e.now.value?.contextUri
                            val radio = kotlinx.coroutines.withTimeout(10_000L) {
                                spotify.extras.radio(seed)
                                    ?: ctxUri?.takeIf {
                                        it.startsWith("spotify:playlist:") || it.startsWith("spotify:album:") || it.startsWith("spotify:artist:")
                                    }?.let { spotify.extras.radio(it) }
                                    ?: error("radio unavailable")
                            }
                            if (!stillOnEndedSong()) return@runCatching
                            val tracks = kotlinx.coroutines.withTimeout(10_000) {
                                spotify.playlists.tracks(radio, 0, 30).items
                            }.filter { it.uri != seed && it.uri.startsWith("spotify:track:") }
                            if (!stillOnEndedSong()) return@runCatching
                            val first = tracks.firstOrNull() ?: error("radio returned no next song")
                            log("autoplay: continuing in song radio")
                            e.play(radio, first.uri)
                        }.onFailure { t ->
                            if (t is kotlinx.coroutines.CancellationException) throw t
                            log("autoplay failed: ${t.javaClass.simpleName}: ${t.message}")
                            // A radio we could not ask must not end the music. The song alone
                            // lets Spotify's own autoplay choose what comes next; once per song
                            // so a radio that keeps failing cannot loop on the same track.
                            val now = System.currentTimeMillis()
                            if (now - (autoplayFallbackAt[seed] ?: 0L) > 60_000) {
                                if (autoplayFallbackAt.size > 64) autoplayFallbackAt.clear()
                                autoplayFallbackAt[seed] = now
                                request.launch {
                                    runCatching { if (engine === e) e.play(seed) }
                                        .onFailure { log("autoplay fallback failed: ${it.message}") }
                                }
                            }
                        }
                    }
                }
            }
        }
        log("starting: widevine ${WidevineInfo.summary}, ${config.deviceName}, app ${config.appVersion}")
        try {
            e.start()
        } catch (t: Throwable) {
            engine = null; player = null; engineObservers = null
            dispose(e, p, observers)
            throw t
        }
        rememberDevice(e.deviceId, e.spclient)
        log("registered ${e.deviceId.take(8)}… on ${e.spclient.substringAfter("://")}, http ${chromium.status}")
        _current.value = e
        e
    }

    private suspend fun dropped(e: NativeEngine): Boolean {
        lock.withLock {
            if (engine !== e) return false
            log("the dealer closed: the engine leaves the account until its next use")
            val oldPlayer = player
            val oldObservers = engineObservers
            engine = null; player = null; _current.value = null
            engineObservers = null
            dispose(e, oldPlayer, oldObservers)
        }
        deregisterPreviousDevice()
        return true
    }

    private suspend fun stop() = lock.withLock {
        val stopped = engine
        val stoppedId = stopped?.deviceId
        val oldPlayer = player
        val oldObservers = engineObservers
        engine = null
        player = null
        engineObservers = null
        _current.value = null
        dispose(stopped, oldPlayer, oldObservers)
        if (stoppedId != null) clearRememberedDevice(stoppedId)
        log("stopped")
    }

    /** Local audio stops immediately; a dead network cannot hold the next engine behind close(). */
    private suspend fun dispose(e: NativeEngine?, p: Media3DrmPlayer?, observers: Job?): Unit = withContext(NonCancellable) {
        observers?.cancel()
        p?.release()
        if (e != null) runCatching { withTimeout(3_000L) { e.close() } }
            .onFailure { log("close failed or timed out: ${it.message}") }
    }

    /** The player as the engine sees it, plus the time from the command to the first audio. */
    private class Observed(private val inner: DrmPlayer) : DrmPlayer by inner {
        private val latency get() = MyspotiRuntime.spotify.player.latency
        @Volatile private var timing: Int? = null

        override fun load(media: app.myspoti.engine.PlayableMedia, positionMs: Long, playWhenReady: Boolean,
            licence: app.myspoti.engine.LicenceChannel) {
            timing = if (playWhenReady && !mirrors) latency.dispatch(Backend.NATIVE) else null
            inner.load(media, positionMs, playWhenReady, licence)
        }

        override fun resume() {
            timing = if (!mirrors) latency.dispatch(Backend.NATIVE) else null
            inner.resume()
        }

        override fun setListener(listener: (PlayerEvent) -> Unit) = inner.setListener { ev ->
            if (ev is PlayerEvent.Playing && !mirrors) {
                timing?.let { id -> latency.finish(id, Backend.NATIVE)?.let { AppLog.d(it) } }
            }
            if (ev is PlayerEvent.Playing && commandAtMs > 0) {
                log("time to first audio ${System.currentTimeMillis() - commandAtMs} ms from the command")
                commandAtMs = 0
            }
            if (ev is PlayerEvent.Error || ev is PlayerEvent.Ended || ev is PlayerEvent.Loaded || ev is PlayerEvent.Seeked) log("player $ev")
            listener(ev)
        }
    }

    /** The engine's HTTP with one line per call: what was reported, never a token or a query string. */
    private class LoggedHttp(private val inner: Http) : Http {
        override suspend fun request(request: HttpRequest): HttpResponse {
            val t0 = System.currentTimeMillis()
            val what = describe(request)
            return try {
                inner.request(request).also { r ->
                    log("${request.method} $what -> ${r.status} ${r.body.size} B in ${System.currentTimeMillis() - t0} ms")
                    // What Spotify says of a request it refuses (an error text, never a token).
                    if (r.status in 400..499 && r.status != 401) log("refused ${r.status}: ${r.text().take(300)}")
                }
            } catch (t: Throwable) {
                log("${request.method} $what failed after ${System.currentTimeMillis() - t0} ms: ${t.message}")
                throw t
            }
        }

        private fun describe(r: HttpRequest): String {
            val path = r.url.substringBefore("#").substringBefore("?").substringAfter("://")
            val body = r.body ?: return path
            val text = body.decodeToString()
            return runCatching {
                when {
                    path.endsWith("/state") -> Json.parseToJsonElement(text).jsonObject.let { o ->
                        val sub = o["sub_state"] as? kotlinx.serialization.json.JsonObject
                        "state ${o["debug_source"]?.jsonPrimitive?.content} seq=${o["seq_num"]} pos=${sub?.get("position")} prev=${o["previous_position"]}"
                    }
                    "/melody/v1/msg/batch" in path -> "melody " + Json.parseToJsonElement(text).jsonObject["messages"]!!.jsonArray
                        .joinToString(",") { it.jsonObject["type"]!!.jsonPrimitive.content }
                    "/audio/license" in path -> "licence challenge ${body.size} B"
                    else -> path
                }
            }.getOrDefault(path)
        }
    }
}

/**
 * Whether an "ad stalled" engine failure (see [NativeAudio]) should advance to the next song on
 * Spotify: only when the engine is the heard player. While the mirror holds it ([mirrors]) or the
 * local player has a queue ([localActive]), the heard song is the local player's and goes on;
 * the engine is left aside and the mirror moves to the page.
 */
internal fun adStallAdvances(mirrors: Boolean, localActive: Boolean): Boolean = !mirrors && !localActive
