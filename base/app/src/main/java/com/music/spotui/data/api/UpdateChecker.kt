package com.music.spotui.data.api

import android.content.Context
import android.util.Log
import app.myspoti.engine.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Request
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/**
 * Checks the configured private feed, public OriginOS releases or the upstream channel.
 * Automatic checks at most once an hour (launch/resume) and every 6 h while open. Public OriginOS
 * releases open on GitHub. Configured direct feeds use [AppUpdater].
 */
object UpdateChecker {
    /** [apkUrl]: the release's signed APK; blank when the release has none (then its page opens). */
    data class Release(
        val version: String, val pageUrl: String, val notes: String = "", val apkUrl: String = "",
        val versionCode: Long = 0, val sha256: String? = null,
    )

    private const val ORIGINOS_FEED = "https://api.github.com/repositories/1495083747/releases?per_page=20"
    private val originTag = Regex("""originos-([0-9]+\.[0-9]+\.[0-9]+)-([0-9]+)""")
    private val source by lazy {
        when {
            personal -> BuildConfig.PERSONAL_UPDATE_URL
            BuildConfig.APPLICATION_ID == "com.spotify.music" && !BuildConfig.DEBUG &&
                "-originos." in BuildConfig.VERSION_NAME && "arm64-v8a" in deviceAbis -> ORIGINOS_FEED
            else -> BuildConfig.UPDATE_BASE_URL
        }
    }
    private val personal = BuildConfig.PERSONAL_UPDATE_URL.isNotEmpty()

    /** Launch / resume check: not more often than this (releases can come several a day). */
    const val INTERVAL_MS = 3_600_000L
    /** While the app stays open, the check runs again this often. */
    const val PERIODIC_MS = 6 * 3_600_000L
    private const val RETRY_MS = 10 * 60_000L
    private const val MAX_RELEASES_BYTES = 2 * 1024 * 1024
    private val APK_FILENAME_RE = Regex("[A-Za-z0-9._-]+\\.apk")
    private val VERSION_TAG_RE = Regex("v?\\d+(\\.\\d+)+(-[0-9A-Za-z.]+)?(\\+[0-9A-Za-z.-]+)?")
    private val MD_LINK_RE = Regex("\\[([^]]+)]\\([^)]+\\)")
    private val MD_BULLET_RE = Regex("^(\\s*)[-*] ")
    private val TRAILING_NUM_RE = Regex("(\\d+)$")
    private val http by lazy {
        OkHttpClient.Builder().connectTimeout(8, TimeUnit.SECONDS).readTimeout(8, TimeUnit.SECONDS)
            .callTimeout(10, TimeUnit.SECONDS).addInterceptor(com.music.spotui.data.DataSaver.interceptor).build()
    }
    private val personalHttp by lazy { PersonalUpdateFeed.client(http.newBuilder()) }

    /** Answer of [refresh]: the check always asks GitHub, whatever was cached. */
    sealed interface Outcome {
        data class Found(val release: Release) : Outcome
        data object UpToDate : Outcome
        /** [rateLimited]: GitHub refused for too many requests (about an hour on a shared network). */
        data class Failed(val rateLimited: Boolean) : Outcome
    }

    private sealed interface Fetch {
        data class Ok(val release: Release?) : Fetch
        data class Err(val rateLimited: Boolean) : Fetch
    }

    /** When the last successful check ran (epoch ms), 0 if never. */
    fun lastChecked(context: Context): Long =
        context.getSharedPreferences("updates", Context.MODE_PRIVATE).getLong("checked_at", 0L)

    /**
     * Automatic check (launch, resume, periodic). [manual]: a release dismissed with "Later" is
     * offered again (the automatic check stays quiet about it). Skipped when the last
     * successful check is less than [INTERVAL_MS] old; a failed one is retried after [RETRY_MS]
     * and never erases the release already known.
     */
    suspend fun check(context: Context, manual: Boolean = false): Release? = withContext(Dispatchers.IO) {
        val repo = source
        if (repo.isBlank()) return@withContext null
        val prefs = context.getSharedPreferences("updates", Context.MODE_PRIVATE)
        val now = System.currentTimeMillis()
        if (prefs.getString("source", null) == repo && (now - prefs.getLong("checked_at", 0L) < INTERVAL_MS || now - prefs.getLong("tried_at", 0L) < RETRY_MS)) return@withContext pending(prefs, manual)
        store(prefs, fetch(repo, force = false), now)
        pending(prefs, manual)
    }

    /**
     * "Check now" from Settings: bypasses the throttle, the stored answer and every HTTP/CDN
     * cache, and says what happened.
     */
    suspend fun refresh(context: Context): Outcome = withContext(Dispatchers.IO) {
        val repo = source
        if (repo.isBlank()) return@withContext Outcome.UpToDate
        val prefs = context.getSharedPreferences("updates", Context.MODE_PRIVATE)
        val result = fetch(repo, force = true)
        store(prefs, result, System.currentTimeMillis())
        when (result) {
            is Fetch.Err -> Outcome.Failed(result.rateLimited)
            is Fetch.Ok -> pending(prefs, manual = true)?.let { Outcome.Found(it) } ?: Outcome.UpToDate
        }
    }

    private fun store(prefs: android.content.SharedPreferences, result: Fetch, now: Long) {
        val e = prefs.edit()
        if (prefs.getString("source", null) != source) {
            e.remove("version").remove("url").remove("notes").remove("apk").remove("version_code").remove("sha256")
                .remove("checked_at").putString("source", source)
        }
        when (result) {
            // A failure keeps the last answer: "up to date" must not come from a failed request.
            is Fetch.Err -> e.putLong("tried_at", now)
            is Fetch.Ok -> e.putLong("checked_at", now).putLong("tried_at", 0L)
                .putString("version", result.release?.version).putString("url", result.release?.pageUrl)
                .putString("notes", result.release?.notes).putString("apk", result.release?.apkUrl)
                .putLong("version_code", result.release?.versionCode ?: 0)
                .putString("sha256", result.release?.sha256)
        }
        e.apply()
    }

    private fun fetch(repo: String, force: Boolean): Fetch = try {
        if (personal) fetchPersonal(repo.toHttpUrl(), force) else fetchReleases(repo, force)
    } catch (e: Exception) { Log.w("UpdateChecker", "release check failed: ${e.javaClass.simpleName}"); Fetch.Err(false) }

    private fun fetchReleases(repo: String, force: Boolean): Fetch {
        val endpoint = if (repo == ORIGINOS_FEED) repo else "$repo/api/v1/repos/carunodev/Revera/releases?limit=20"
        val bust = if (force) "&_=${System.currentTimeMillis()}" else ""
        val url = "$endpoint$bust"
        val request = Request.Builder().url(url).header("Accept", "application/json")
            .apply { if (force) { header("Cache-Control", "no-cache, no-store, max-age=0"); header("Pragma", "no-cache") } }.build()
        return http.newCall(request).execute().use { r ->
            if (!r.isSuccessful) return@use Fetch.Err(r.code == 429 || (r.code == 403 && r.header("x-ratelimit-remaining") == "0"))
            val text = r.body.byteStream().readBoundedBytes(MAX_RELEASES_BYTES).decodeToString()
            val list = org.json.JSONArray(text).let { a -> (0 until a.length()).mapNotNull { a.optJSONObject(it) } }
            if (repo == ORIGINOS_FEED) return@use Fetch.Ok(newestOriginOs(list))
            // Betas and releases are two apps (different package names, one cannot update the
            // other): each one is offered its own channel only.
            // A pre-release that is not a version of the app (a test build's tag) is never offered.
            Fetch.Ok(newest(list, directBase = repo))
        }
    }

    // Public releases have no Android version code in their metadata. Offer the release
    // page only, and leave APK selection and installation to the user and Android.
    internal fun newestOriginOs(releases: List<JSONObject>): Release? = releases.mapNotNull { item ->
        if (item.optBoolean("draft") || item.optBoolean("prerelease")) return@mapNotNull null
        val tag = item.optString("tag_name")
        val (version, build) = originTag.matchEntire(tag)?.destructured ?: return@mapNotNull null
        val assets = item.optJSONArray("assets") ?: return@mapNotNull null
        if ((0 until assets.length()).none {
                assets.optJSONObject(it)?.optString("name") == "Spotify-OriginOS-arm64.apk"
            }) return@mapNotNull null
        Release("$version-originos.$build", "https://github.com/ezrasong/sonolyth/releases/tag/$tag",
            cleanNotes(item.optString("body")))
    }.reduceOrNull { best, next -> if (isNewer(next.version, best.version)) next else best }

    private fun fetchPersonal(base: okhttp3.HttpUrl, force: Boolean): Fetch {
        val request = Request.Builder().url(checkNotNull(base.resolve("latest.json")))
            .header("Accept", "application/json")
            .apply { if (force) header("Cache-Control", "no-cache") }.build()
        return personalHttp.newCall(request).execute().use { response ->
            if (!response.isSuccessful) return@use Fetch.Err(response.code == 429)
            val body = response.body.source()
            require(!body.request(16_385)) { "Update manifest is too large" }
            Fetch.Ok(personalRelease(JSONObject(body.readUtf8()), base, BuildConfig.APPLICATION_ID))
        }
    }

    internal fun personalRelease(manifest: JSONObject, base: okhttp3.HttpUrl, packageName: String): Release {
        val version = manifest.getString("versionName")
        val code = manifest.getLong("versionCode")
        val sha = manifest.getString("sha256")
        require(manifest.getString("packageName") == packageName && isVersionTag(version) && code > 0 &&
            sha.matches(Regex("[0-9a-f]{64}"))) { "Invalid personal update manifest" }
        return Release(version, "", apkUrl = checkNotNull(base.resolve("$code.apk")).toString(),
            versionCode = code, sha256 = sha)
    }

    /**
     * The newest release of this app and channel in [releases] (GitHub's list): a stable build takes
     * releases, a beta pre-releases, and only those that carry this app's APK for this phone. The
     * repository also holds Myspoti's releases (2.x, numbered above this app's 1.x, with Myspoti APKs
     * this app cannot install): read as this app's, they were offered as updates opening their page.
     */
    internal fun newest(releases: List<JSONObject>, beta: Boolean = isBeta, abis: List<String> = deviceAbis, name: String = BuildConfig.APK_NAME, directBase: String? = null): Release? =
        releases.filter { !it.optBoolean("draft") && it.optBoolean("prerelease") == beta && isVersionTag(it.optString("tag_name")) }
            .map { release ->
                val tag = release.getString("tag_name")
                val asset = apkAsset(release, beta, abis, name)
                Release(tag.removePrefix("v"), release.optString("html_url"), cleanNotes(release.optString("body")),
                    if (directBase == null) asset else directAsset(asset, tag, directBase))
            }
            .filter { it.apkUrl.isNotEmpty() }
            .reduceOrNull { best, next -> if (isNewer(next.version, best.version)) next else best }

    internal fun directAsset(asset: String, tag: String, directBase: String): String {
        val url = asset.toHttpUrlOrNull() ?: return ""
        val project = BuildConfig.PROJECT_URL.toHttpUrl()
        val path = url.pathSegments
        val expected = project.pathSegments + listOf("releases", "download", tag)
        if (url.scheme != project.scheme || url.host != project.host || url.port != project.port ||
            path.dropLast(1) != expected || !APK_FILENAME_RE.matches(path.last())) return ""
        val base = directBase.toHttpUrlOrNull() ?: return ""
        if (base.scheme != "https") return ""
        return base.newBuilder().encodedPath(url.encodedPath).build().toString()
    }

    /** Re-validates a direct APK URL (from cache or caller) against [directBase] and release path structure. */
    internal fun validateDirectApkUrl(apkUrl: String, version: String, directBase: String = BuildConfig.UPDATE_BASE_URL): String {
        if (apkUrl.isBlank() || directBase.isBlank()) return ""
        val url = apkUrl.toHttpUrlOrNull() ?: return ""; val base = directBase.toHttpUrlOrNull() ?: return ""
        val project = BuildConfig.PROJECT_URL.toHttpUrlOrNull() ?: return ""
        if (url.scheme != "https" || base.scheme != "https" || url.host != base.host || url.port != base.port) return ""
        val path = url.pathSegments; val prefix = project.pathSegments + listOf("releases", "download")
        if (path.size != prefix.size + 2 || path.take(prefix.size) != prefix) return ""
        val tag = path[prefix.size]
        if ((tag != version && tag != "v$version") || !APK_FILENAME_RE.matches(path.last())) return ""
        return url.toString()
    }

    /** The newer release last seen, dismissed or not (no request): what Settings > About shows. */
    fun known(context: Context): Release? =
        pending(context.getSharedPreferences("updates", Context.MODE_PRIVATE), true)

    /** The latest release known, if newer than this build and (unless [manual]) not dismissed. */
    private fun pending(prefs: android.content.SharedPreferences, manual: Boolean = false): Release? {
        if (prefs.getString("source", null) != source) return null
        val version = prefs.getString("version", null) ?: return null
        val url = prefs.getString("url", null) ?: return null
        val apk = prefs.getString("apk", null).orEmpty()
        val release = Release(version, url, prefs.getString("notes", null).orEmpty(),
            if (personal) apk else validateDirectApkUrl(apk, version, source),
            prefs.getLong("version_code", 0), prefs.getString("sha256", null))
        if (!manual && prefs.getString("dismissed", null) == dismissalKey(release)) return null
        return release.takeIf { isUpdate(it, BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE.toLong()) }
    }

    /** The ABIs a release carries one APK for, and their names in it (as app/build.gradle.kts `collectApks`). */
    internal val RELEASE_ABIS = mapOf("arm64-v8a" to "ARMv8", "armeabi-v7a" to "ARMv7")

    /** "v2.4.0", "2.5.0-beta.1": a version of the app, not some other tag ("automix2-build205"). */
    internal fun isVersionTag(tag: String): Boolean = VERSION_TAG_RE.matches(tag)

    /**
     * The release's APK download link for this app's channel and this phone. A release carries
     * `<name>-<version>-ARMv8.apk`, `-ARMv7.apk`, `-universal.apk` and `-TV.apk` (betas:
     * `<name>-Beta-<version>-...`), [name] following the app id (see APK_NAME in
     * app/build.gradle.kts), and the first of [abis] (the phone's, most preferred first) that has
     * one wins, so a 64-bit phone that also runs armeabi-v7a takes ARMv8. Only this app's and this
     * channel's APK: another one (the other channel, or Myspoti's own `Myspoti-...` builds) is a
     * different package that Android cannot install over this one, so a name that matches none
     * (or no APK for this phone's ABIs) gives no link, and the release page opens instead.
     */
    internal fun apkAsset(release: JSONObject, beta: Boolean = isBeta, abis: List<String> = deviceAbis, name: String = BuildConfig.APK_NAME): String {
        val assets = release.optJSONArray("assets") ?: return ""
        val version = release.optString("tag_name").removePrefix("v")
        val named = "${if (beta) "$name-Beta" else name}-$version"
        val byName = (0 until assets.length()).map { assets.getJSONObject(it) }.associateBy { it.optString("name") }
        return abis.filter { it in RELEASE_ABIS }.map { "$named-${RELEASE_ABIS.getValue(it)}.apk" }
            .firstNotNullOfOrNull { byName[it] }?.optString("browser_download_url").orEmpty()
    }

    /** This phone's ABIs, most preferred first. */
    private val deviceAbis: List<String> get() = android.os.Build.SUPPORTED_ABIS.toList()

    fun dismiss(context: Context, release: Release) {
        context.getSharedPreferences("updates", Context.MODE_PRIVATE).edit()
            .putString("dismissed", dismissalKey(release)).apply()
    }

    private fun dismissalKey(release: Release) = if (release.versionCode > 0) "code:${release.versionCode}" else release.version

    internal fun isUpdate(release: Release, version: String, versionCode: Long): Boolean =
        if (release.versionCode > 0) release.versionCode > versionCode else isNewer(release.version, version)

    /**
     * The release description as plain lines for the update window: the CHANGELOG section,
     * without GitHub's generated part, Markdown emphasis or link syntax.
     */
    fun cleanNotes(body: String): String = body
        .substringBefore("**Full Changelog**").substringBefore("## What's Changed")
        .lines().map { it.trimEnd() }
        .filter { it.isNotBlank() }
        .joinToString("\n") { line ->
            line.replace("**", "").replace(MD_LINK_RE, "$1").replace(MD_BULLET_RE, "$1• ")
        }
        .trim()

    /** This build is a beta ("2.0.0-beta.1"). */
    val isBeta get() = BuildConfig.VERSION_NAME.contains("-beta")

    /**
     * "1.10.0" > "1.9.2". A release is newer than its betas ("2.0.0" > "2.0.0-beta.3"), and
     * betas compare by number ("2.0.0-beta.2" > "2.0.0-beta.1").
     */
    fun isNewer(candidate: String, current: String): Boolean {
        // A debug build's commit identifies its source, without changing version ordering.
        val candBase = candidate.substringBefore('+')
        val currBase = current.substringBefore('+')
        fun parts(v: String) = v.substringBefore('-').split('.').map { it.toIntOrNull() ?: 0 }
        val a = parts(candBase); val b = parts(currBase)
        for (i in 0 until maxOf(a.size, b.size)) { val x = a.getOrElse(i) { 0 }; val y = b.getOrElse(i) { 0 }; if (x != y) return x > y }
        fun revision(v: String) = v.substringAfter('-', "").toLongOrNull() ?: 0L
        val ra = revision(candBase); val rb = revision(currBase); if (ra != rb) return ra > rb
        fun beta(v: String) = if (!v.contains('-')) Int.MAX_VALUE else TRAILING_NUM_RE.find(v)?.value?.toIntOrNull() ?: 0
        return beta(candBase) > beta(currBase)
    }
}
