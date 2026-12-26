package app.myspoti.spotify

internal const val SKIP_COMMAND_TIMEOUT_MS = 3_500L
/** A reloaded page reports its restored state within that long. */
internal const val RESTORE_WAIT_MS = 6_000L
/** After a play on a new page, how long its queue is given to be reported before the user's is added again. */
internal const val REQUEUE_WAIT_MS = 2_000L
/** How long a play on a new page waits for its device to join Spotify Connect (see [awaitDeviceJoined]). */
internal const val JOIN_WAIT_MS = 5_000L
/** How long after a play on a new page its DEVICE_NOT_FOUND is waited for (seen 0.5 s after). */
internal const val DEVICE_LOST_WAIT_MS = 3_000L
/** A page going away reports "nothing plays" that long before it is gone, at most. */
internal const val UNLOAD_NULL_MS = 5_000L
/** Two kinds of command refused within this: the account is refused everything. */
internal const val REFUSED_KINDS_MS = 120_000L
/** The "refused everything" message, at most once in this. */
internal const val REFUSED_TOLD_GAP_MS = 30_000L
/** Errors of a page not able to take a command yet (see [command]). */
internal val TRANSIENT = listOf("No such device", "not ready", "page reloaded", "local player is disabled")
/** Refusals of a page being reloaded: a skip is then held (see [Intent]). */
internal val RELOADING = listOf("local player is disabled", "not ready", "page reloaded")
/** A held skip is forgotten after that long (an ad break and a reload fit in it). */
internal const val INTENT_MAX_MS = 90_000L
/** The intent is asked for at most that often. */
internal const val INTENT_REPLAY_MS = 4_000L
/** Plays of the intent at most, after an ad or a reload. */
internal const val INTENT_PLAYS = 3
internal const val COMMAND_RETRIES = 3
internal const val COMMAND_RETRY_MS = 700L
internal const val READY_WAIT_MS = 30_000L
/** After a reload, the song is asked for again that many times at most. */
internal const val RESTORE_ATTEMPTS = 3
/** A restore that has not started the song by then is tried again. */
internal const val RESTORE_CHECK_MS = 5_000L
internal const val RESTORE_GAP_MS = 1_500L
/** The media element read each tick; a page that cannot answer that fast is pinged. */
internal const val MEDIA_TIMEOUT_MS = 3_000L
internal const val LEVEL_TIMEOUT_MS = 3_000L
/** A song the page says it plays here while its media element stands still that long. */
internal const val SILENT_MS = 6_000L
/** The first gap between two reloads for a stale token (see [authReloadGap]). */
internal const val AUTH_RELOAD_GAP_MS = 60_000L
/** How long a play on a new page whose device has not joined waits for it before the page is loaded again. */
internal const val UNJOINED_WAIT_MS = 20_000L
/** Loads again for a page whose device never joined, before it is left to the next play. */
internal const val UNJOINED_RELOADS = 2
/** A play sent to a page whose device joined later than this is not sent again. */
internal const val UNJOINED_REPLAY_MS = 10 * 60_000L
internal const val SILENT = "silent"
/** HTMLMediaElement.HAVE_FUTURE_DATA: below it, the element cannot play on. */
internal const val HAVE_FUTURE_DATA = 3
/** HTMLMediaElement.NETWORK_LOADING: the element is actively downloading media data. */
internal const val NETWORK_LOADING = 2

/** The next song is preloaded once the current one has played that long. */
internal const val PRELOAD_AFTER_MS = 2_000L
/** Licence answers of each page logged with what they were for (see [onLicence]). */
internal const val PAGE_LICENCES_LOGGED = 3
/** Licences refused within [LICENCE_REFUSALS_MS] that stop playback (see [LicenceRefusals]). */
internal const val LICENCE_REFUSALS = 3
internal const val LICENCE_REFUSALS_MS = 10_000L
/** Repeated 5xx audio licence errors within [LICENCE_SERVER_ERRORS_MS] that pause direct playback. */
internal const val LICENCE_SERVER_ERRORS = 3
internal const val LICENCE_SERVER_ERRORS_MS = 45_000L
/**
 * Volume steps of the fade before a skip, [FADE_OUT_STEP_MS] apart: about 220 ms down to
 * -40 dB in even decibel steps, which the ear hears as one smooth bow-out. The 36 ms
 * three-step fade before it sounded like a cut. The command goes out while it runs, so
 * the next song is not delayed by it.
 */
// Never 0: Chromium pauses a hidden page's media that (re)starts at volume 0 (a
// "previous" that restarts the song stayed paused); the bridge keeps a floor.
internal val FADE_OUT_STEPS: List<Double> = (1..13).map { Math.pow(10.0, -40.0 * it / 13 / 20) } + 0.002
internal const val FADE_OUT_STEP_MS = 16L
/**
 * The way back on the next song, from its first sound: only enough not to click, it is
 * the song's start.
 */
internal const val SKIP_RISE_MS = 80L
/** Max wait for track-change state before restoring volume after a normal skip. */
internal const val QUICK_SKIP_RESTORE_MAX_MS = 500L
/** A crossfade already below this share of the target level has nothing left to fade before a skip. */
internal const val SKIP_HOLD_LEVEL = 0.1
/** The volume guard keeps off this much longer after a ramp of ours, for a media read taken during it. */
internal const val LEVEL_HELD_GRACE_MS = 400L
/**
 * The page holds the sound through a change of song at most this long (see [fade]): a skip
 * the page never answers, a next song that never starts. [riseWhenSongPlays] brings it up sooner.
 */
internal const val SWITCH_HOLD_MAX_MS = 12_000L
/** A next song still buffering after this is brought up anyway (see [riseWhenSongPlays]). */
internal const val SWITCH_BUFFER_MAX_MS = 8_000L
internal const val FADE_STEP_MS = 12L
/** Crossfade: the setting's range (seconds, 0 = off). */
internal const val CROSSFADE_MAX_SECONDS = 12
/**
 * Where a crossfade's ramp down ends, as a share of the page player's own level. Not 0:
 * the page keeps a floor on the element (see [FADE_STEPS]), and a media element set to 0
 * is paused by Chromium.
 */
internal const val CROSSFADE_FLOOR = 0.02
/** The floor the bridge itself keeps on a media element. */
internal const val CROSSFADE_SILENT = 0.001
/** One ramp step per that many ms; the page runs them itself (see [fade]). */
internal const val CROSSFADE_STEP_MS = 100L
/** A 12 s ramp at 100 ms a step; more steps would not be heard. */
internal const val CROSSFADE_MAX_STEPS = 60
/**
 * How long after the ramp was due the level is put back whatever the page did: a song
 * that stalled, a state lost in a reload, a repeated track. A volume left down is the
 * failure a user cannot work around.
 */
internal const val CROSSFADE_FAILSAFE_MS = 6_000L
/** The next song's ramp up: short, it is already playing. Ends on the own level. */
/** The song after a crossfade rises back to its level in this long. */
internal const val CROSSFADE_IN_MS = 600L
/** Play commands: the page answers within a few seconds or not at all. */
internal const val PLAY_TIMEOUT_MS = 10_000L
/** A refusal that long after a play belongs to it. */
internal const val REFUSED_WINDOW_MS = 5_000L
internal const val JAM_LIST_PREFIX = "spotify:list:jam-list:"
/** A play that leaves the page's repeat mode other than the user's: set again if it shows within this long. */
internal const val REPEAT_RESTORE_MS = 20_000L
/** An acknowledged command that never played is told 10 s after it was sent. */
internal const val LATE_REFUSED_WINDOW_MS = 25_000L
/** An ad starting this soon after a song is picked came in its place. */
internal const val PICK_AD_MS = 8_000L
/** Maximum age of a pick deferred by an ad. */
internal const val PICK_REPLAY_MS = 120_000L
/** How long a resume waits for a page that went silent while paused before loading it again. */
internal const val RESUME_PING_MS = 1_500L
/** A resumed song rises from silence to its level in this long, along the ear's curve. */
internal const val RISE_MS = 500L
/** How long the rise waits for sound before the level simply comes back. */
internal const val RISE_WAIT_MS = 4_000L
/** A skip held by an ad or a reload is given this long to end before the watch judges it. */
internal const val SKIP_HELD_MAX_MS = 30_000L
/** Never two "frozen page" reloads closer than that. */
internal const val FROZEN_RELOAD_GAP_MS = 60_000L
/**
 * Consecutive silent ticks before the page is called dead and reloaded. One miss is not
 * enough: a busy main thread looks exactly like a frozen page for a couple of seconds, and
 * the reload that followed was itself the interruption the user complained about.
 */
internal const val FROZEN_MISSES = 2
/** The volume is checked every that many ticks. */
internal const val VOLUME_CHECK_TICKS = 3
internal const val STUCK_MS = 8_000L
/** A song over with nothing after it: the next song, quickly. */
internal const val END_STUCK_MS = 1_000L
internal const val WATCH_TICK_MS = 2_000L
/** The page's lowest streaming level (24 kbit/s), used while it only mirrors (see [setMirroring]). */
internal const val MIRROR_QUALITY = "low"
/** Nothing plays: the watcher looks only this often, or when the page pushes a state (see [watchStalls]). */
internal const val WATCH_IDLE_TICK_MS = 60_000L
/** Another device of the account plays: the same, a little more often (its end of song, a transfer back missed). */
internal const val WATCH_ELSEWHERE_TICK_MS = 30_000L
/** The watcher's look while the page only mirrors an extension's song (it was every 2 s). */
internal const val WATCH_MIRROR_TICK_MS = 10_000L
/** After a pushed state woke the watcher, before it looks (a resumed element has moved by then). */
internal const val WAKE_SETTLE_MS = 400L
/** A page not heard from for this long is pinged before a resume (see [resumePage]). */
internal const val RESUME_UNHEARD_MS = 10_000L
/** The shortest look when a stall is due: the media element still moves visibly in it (over 0.25 s). */
internal const val DUE_TICK_MIN_MS = 500L
/** Buffering longer than this on one song is a stall, not a slow network. */
internal const val BUFFERING_STALL_MS = 25_000L
/** An ad break the page has said nothing about for this long is read again (see [watchStalls]). */
internal const val AD_STATE_RECHECK_MS = 4_000L
