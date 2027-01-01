/* SPDX-License-Identifier: GPL-3.0-only */
package app.myspoti.ytmusic

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class YtmStreamResolverTest {
    private val json = Json { ignoreUnknownKeys = true }

    @Test fun parsesDirectAudioFormatsAndIgnoresCipherOrVideoEntries() {
        val root = json.parseToJsonElement(
            """
            {
              "streamingData": {
                "adaptiveFormats": [
                  {
                    "itag": 18,
                    "mimeType": "video/mp4; codecs=\"avc1.42001E\"",
                    "bitrate": 500000,
                    "url": "https://example.com/video.mp4"
                  },
                  {
                    "itag": 140,
                    "mimeType": "audio/mp4; codecs=\"mp4a.40.2\"",
                    "averageBitrate": 129000,
                    "audioSampleRate": "44100",
                    "approxDurationMs": "210000",
                    "url": "https://example.com/audio-140.m4a"
                  },
                  {
                    "itag": 141,
                    "mimeType": "audio/mp4; codecs=\"mp4a.40.2\"",
                    "averageBitrate": 256000,
                    "audioSampleRate": "44100",
                    "approxDurationMs": "210000",
                    "signatureCipher": "s=abc&url=https://example.com/cipher.m4a"
                  },
                  {
                    "itag": 251,
                    "mimeType": "audio/webm; codecs=\"opus\"",
                    "averageBitrate": 160000,
                    "audioSampleRate": "48000",
                    "approxDurationMs": "210000",
                    "url": "https://example.com/audio-251.webm"
                  }
                ]
              }
            }
            """.trimIndent(),
        ) as JsonObject

        val formats = YtmStreamResolver.parseAudioFormats(root)
        assertEquals(2, formats.size)

        val bestOpus = YtmStreamResolver.selectBestFormat(formats, preferOpus = true)
        assertNotNull(bestOpus)
        assertEquals(251, bestOpus?.itag)
        assertEquals("webm", YtmStreamResolver.extForMime("audio/webm"))
        assertEquals("OPUS", YtmStreamResolver.codecLabel(bestOpus?.mimeType.orEmpty()))

        val fallbackM4a = YtmStreamResolver.selectBestFormat(formats.filter { it.itag != 251 }, preferOpus = true)
        assertNotNull(fallbackM4a)
        assertEquals(140, fallbackM4a?.itag)
        assertEquals("m4a", YtmStreamResolver.extForMime("audio/mp4"))
        assertEquals("AAC", YtmStreamResolver.codecLabel(fallbackM4a?.mimeType.orEmpty()))
    }

    @Test fun returnsNullWhenNoAudioFormatsExist() {
        val root = json.parseToJsonElement("""{"streamingData":{"adaptiveFormats":[]}}""") as JsonObject
        val formats = YtmStreamResolver.parseAudioFormats(root)
        assertNull(YtmStreamResolver.selectBestFormat(formats, preferOpus = true))
    }
}
