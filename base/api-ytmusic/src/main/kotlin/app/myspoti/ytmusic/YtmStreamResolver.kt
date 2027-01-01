/* SPDX-License-Identifier: GPL-3.0-only */
package app.myspoti.ytmusic

import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.IOException
import java.util.Locale
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** Direct audio stream resolved from YouTube Music InnerTube using the active session when accepted. */
data class YtmResolvedStream(
    val videoId: String,
    val url: String,
    val headers: Map<String, String>,
    val mimeType: String,
    val ext: String,
    val bitrate: Int,
    val sampleRateHz: Int?,
    val durationMs: Long,
    val itag: Int,
    val usedSessionAuth: Boolean,
    val codec: String,
)

/**
 * Resolves direct playable/downloadable audio stream URLs from `music.youtube.com/youtubei/v1/player`
 * using the user's current session cookies when available (with automatic unauthenticated retry per
 * client profile if a mobile client rejects web cookies).
 */
class YtmStreamResolver(
    private val http: OkHttpClient,
    private val cookies: suspend () -> String?,
    private val language: () -> String = { "en" },
    private val country: () -> String = { "US" },
    private val nowSeconds: () -> Long = { System.currentTimeMillis() / 1000 },
    private val playerUrl: String = PLAYER_URL,
) {
    internal data class ClientProfile(
        val clientName: String,
        val clientVersion: String,
        val clientId: String,
        val userAgent: String,
        val deviceMake: String? = null,
        val deviceModel: String? = null,
        val osName: String? = null,
        val osVersion: String? = null,
        val androidSdkVersion: Int? = null,
    )

    internal data class AudioFormat(
        val itag: Int,
        val url: String,
        val mimeType: String,
        val bitrate: Int,
        val sampleRateHz: Int?,
        val durationMs: Long,
    )

    suspend fun resolve(videoId: String, preferOpus: Boolean = true): YtmResolvedStream? {
        if (!Ytm.isVideoId(videoId)) return null
        val cookieHeader = runCatching { cookies() }.getOrNull()
        val sapisid = Ytm.sapisid(cookieHeader)
        val hasSession = !cookieHeader.isNullOrBlank() && sapisid != null

        for (profile in PLAYER_CLIENTS) {
            val attempts = if (hasSession) listOf(true, false) else listOf(false)
            for (withAuth in attempts) {
                val req = buildRequest(videoId, profile, cookieHeader.takeIf { withAuth }, sapisid.takeIf { withAuth })
                val root = executeJson(req) ?: continue
                val status = root.obj("playabilityStatus")?.str("status").orEmpty()
                if (status != "OK") continue
                val formats = parseAudioFormats(root)
                val chosen = selectBestFormat(formats, preferOpus) ?: continue
                val baseMime = chosen.mimeType.substringBefore(';').trim().lowercase(Locale.ROOT)
                val ext = extForMime(baseMime)
                val reqHeaders = buildMap {
                    put("User-Agent", profile.userAgent)
                    if (withAuth && !cookieHeader.isNullOrBlank()) {
                        put("Cookie", cookieHeader)
                    }
                }
                return YtmResolvedStream(
                    videoId = videoId,
                    url = chosen.url,
                    headers = reqHeaders,
                    mimeType = baseMime,
                    ext = ext,
                    bitrate = chosen.bitrate,
                    sampleRateHz = chosen.sampleRateHz,
                    durationMs = chosen.durationMs,
                    itag = chosen.itag,
                    usedSessionAuth = withAuth,
                    codec = codecLabel(chosen.mimeType),
                )
            }
        }
        return null
    }

    private fun buildRequest(
        videoId: String,
        profile: ClientProfile,
        cookieHeader: String?,
        sapisid: String?,
    ): Request {
        val payload = buildJsonObject {
            putJsonObject("context") {
                putJsonObject("client") {
                    put("clientName", profile.clientName)
                    put("clientVersion", profile.clientVersion)
                    profile.deviceMake?.let { put("deviceMake", it) }
                    profile.deviceModel?.let { put("deviceModel", it) }
                    profile.osName?.let { put("osName", it) }
                    profile.osVersion?.let { put("osVersion", it) }
                    profile.androidSdkVersion?.let { put("androidSdkVersion", it) }
                    put("hl", language())
                    put("gl", country())
                }
            }
            put("videoId", videoId)
            put("contentCheckOk", true)
            put("racyCheckOk", true)
        }
        val builder = Request.Builder()
            .url(playerUrl.toHttpUrl())
            .post(payload.toString().toRequestBody(JSON))
            .header("User-Agent", profile.userAgent)
            .header("X-YouTube-Client-Name", profile.clientId)
            .header("X-YouTube-Client-Version", profile.clientVersion)
        if (!cookieHeader.isNullOrBlank() && sapisid != null) {
            builder
                .header("Origin", Ytm.ORIGIN)
                .header("X-Origin", Ytm.ORIGIN)
                .header("Referer", Ytm.HOME_URL)
                .header("X-Goog-AuthUser", "0")
                .header("Cookie", cookieHeader)
                .header("Authorization", Ytm.authorization(sapisid, nowSeconds()))
        }
        return builder.build()
    }

    private suspend fun executeJson(request: Request): JsonObject? {
        val call = http.newCall(request)
        return suspendCancellableCoroutine { cont ->
            cont.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    if (cont.isActive) cont.resume(null)
                }

                override fun onResponse(call: Call, response: Response) {
                    val parsed = try {
                        response.use { r ->
                            if (!r.isSuccessful) return@use null
                            val text = r.body.string()
                            json.parseToJsonElement(text) as? JsonObject
                        }
                    } catch (_: SerializationException) {
                        null
                    } catch (_: IOException) {
                        null
                    }
                    if (cont.isActive) cont.resume(parsed)
                }
            })
        }
    }

    companion object {
        private const val PLAYER_URL = "${Ytm.ORIGIN}/youtubei/v1/player?prettyPrint=false"
        private val JSON = "application/json".toMediaType()
        private val json = Json { ignoreUnknownKeys = true }

        internal val PLAYER_CLIENTS: List<ClientProfile> = listOf(
            ClientProfile(
                "IOS_PRODUCER", "0.147.945", "92",
                "com.google.ios.youtubeproducer/0.147.945 (iPhone16,2; U; CPU iOS 18_3_2 like Mac OS X;)",
                "Apple", "iPhone16,2", "iPhone", "18.3.2.22D82",
            ),
            ClientProfile(
                "VISIONOS", "1.02", "101",
                "Mozilla/5.0 (Macintosh; Intel Mac OS X 15_7_3) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/26.0 Safari/605.1.15",
                "Apple", "RealityDevice17,1", "visionOS", "26.5.23O471",
            ),
            ClientProfile(
                "IOS", "21.26.4", "5",
                "com.google.ios.youtube/21.26.4 (iPhone16,2; U; CPU iOS 18_3_2 like Mac OS X;)",
                "Apple", "iPhone16,2", "iPhone", "18.3.2.22D82",
            ),
            ClientProfile(
                "ANDROID_VR", "1.65.10", "28",
                "com.google.android.apps.youtube.vr.oculus/1.65.10 (Linux; U; Android 12L; eureka-user Build/SQ3A.220605.009.A1) gzip",
                "Oculus", "Quest 3", "Android", "12L", androidSdkVersion = 32,
            ),
        )

        internal fun parseAudioFormats(root: JsonObject): List<AudioFormat> {
            val adaptive = (root.obj("streamingData")?.get("adaptiveFormats") as? JsonArray).orEmpty()
            val out = ArrayList<AudioFormat>(adaptive.size)
            for (elem in adaptive) {
                val obj = elem as? JsonObject ?: continue
                val mime = obj.str("mimeType").orEmpty()
                if (!mime.startsWith("audio/", ignoreCase = true)) continue
                val url = obj.str("url")?.takeIf { it.startsWith("https://") || it.startsWith("http://") } ?: continue
                val itag = (obj["itag"] as? JsonPrimitive)?.intOrNull ?: 0
                val bitrate = (obj["averageBitrate"] as? JsonPrimitive)?.intOrNull
                    ?: (obj["bitrate"] as? JsonPrimitive)?.intOrNull ?: 0
                out += AudioFormat(
                    itag = itag,
                    url = url,
                    mimeType = mime,
                    bitrate = bitrate,
                    sampleRateHz = obj.str("audioSampleRate")?.toIntOrNull(),
                    durationMs = obj.str("approxDurationMs")?.toLongOrNull() ?: 0L,
                )
            }
            return out
        }

        internal fun selectBestFormat(formats: List<AudioFormat>, preferOpus: Boolean = true): AudioFormat? {
            if (formats.isEmpty()) return null
            val opus = formats.filter {
                val lower = it.mimeType.lowercase(Locale.ROOT)
                lower.contains("opus") || lower.startsWith("audio/webm")
            }
            val pool = if (preferOpus && opus.isNotEmpty()) opus else formats
            return pool.maxWithOrNull(
                compareBy<AudioFormat> { it.bitrate }
                    .thenBy {
                        when (it.itag) {
                            251 -> 4
                            250 -> 3
                            249 -> 2
                            141 -> 2
                            140 -> 1
                            else -> 0
                        }
                    },
            )
        }

        internal fun extForMime(baseMime: String): String = when {
            baseMime.contains("mp4") || baseMime.contains("m4a") || baseMime.contains("aac") -> "m4a"
            baseMime.contains("webm") || baseMime.contains("opus") -> "webm"
            baseMime.contains("ogg") -> "ogg"
            else -> "m4a"
        }

        internal fun codecLabel(mimeType: String): String {
            val lower = mimeType.lowercase(Locale.ROOT)
            return when {
                lower.contains("opus") -> "OPUS"
                lower.contains("mp4a") || lower.contains("aac") || lower.contains("mp4") -> "AAC"
                lower.contains("flac") -> "FLAC"
                else -> "AUDIO"
            }
        }
    }
}
