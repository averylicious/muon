package dev.avery.muon

import kotlinx.coroutines.runBlocking
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

/** Platform JSON needs Robolectric; LRCLIB itself is faked by an interceptor, so nothing leaves the machine. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], manifest = Config.NONE)
class LrclibTest {
    @get:Rule val folder = TemporaryFolder()
    private val requests = mutableListOf<Request>()
    private val answers = ArrayDeque<Answer>()
    private var clock = 5_000_000L
    private var jitter = 0.0
    private val backoff = LrclibBackoff({ clock }, { WALL }, { jitter })
    private val client = OkHttpClient.Builder().addInterceptor { chain ->
        requests += chain.request()
        val answer = answers.removeFirstOrNull() ?: error("LRCLIB was asked more often than expected")
        Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(answer.code).message("")
            .apply { answer.retryAfter?.let { header("Retry-After", it) } }
            .body(answer.body.toResponseBody("application/json".toMediaType())).build()
    }.build()
    private val lrclib = Lrclib(AGENT, client, "https://lrclib.test".toHttpUrl(), backoff)
    private val cache by lazy { SyncedLyricsCache(File(folder.root, "synced-lyrics")) }

    private data class Answer(val code: Int, val body: String = "", val retryAfter: String? = null)

    private fun lookUp() = runBlocking { lrclib.synced("Song", "Artist", "Album", 200) }
    private fun lookUpThroughCache(online: Boolean = true) =
        runBlocking { syncedLyrics(cache, if (online) lrclib else null, "Song", "Artist", "Album", 200) }

    @Test fun theExactMatchIsAskedFirstUnderMuonsVersionedName() {
        answers += Answer(200, """{"instrumental":false,"syncedLyrics":"[00:01.00]Hi"}""")
        assertEquals(SyncedLookup.Found("[00:01.00]Hi"), lookUp())
        val request = requests.single()
        assertEquals("/api/get", request.url.encodedPath)
        assertEquals(AGENT, request.header("User-Agent"))
    }

    @Test fun anInstrumentalSongIsNotSearchedFor() {
        answers += Answer(200, """{"instrumental":true,"plainLyrics":null,"syncedLyrics":null}""")
        assertEquals(SyncedLookup.Instrumental, lookUp())
        assertEquals(1, requests.size)
    }

    @Test fun noMatchAnywhereIsMissing() {
        answers += Answer(404, "{}")
        answers += Answer(200, "[]")
        assertEquals(SyncedLookup.Missing, lookUp())
        assertEquals(listOf("/api/get", "/api/search"), requests.map { it.url.encodedPath })
    }

    @Test fun lyricsOverMuonsBudgetCountAsMissing() {
        answers += Answer(200, """{"instrumental":false,"syncedLyrics":"${"a".repeat(LYRICS_TEXT_UNITS + 1)}"}""")
        assertEquals(SyncedLookup.Missing, lookUp())
    }

    @Test fun a429PausesEveryLookupForItsRetryAfter() {
        answers += Answer(429, retryAfter = "120")
        assertThrows(LrclibBusy::class.java) { lookUp() }
        clock += 119_999
        assertThrows(LrclibBusy::class.java) { lookUp() }
        assertEquals(1, requests.size)
        clock += 1
        answers += Answer(404)
        answers += Answer(200, "[]")
        assertEquals(SyncedLookup.Missing, lookUp())
    }

    @Test fun a503HttpDateIsHonouredWithJitter() {
        jitter = 0.5
        val at = DateTimeFormatter.RFC_1123_DATE_TIME.format(Instant.ofEpochMilli(WALL + 10_000).atZone(ZoneOffset.UTC))
        answers += Answer(503, retryAfter = at)
        assertThrows(LrclibBusy::class.java) { lookUp() }
        clock += 11_499
        assertThrows(LrclibBusy::class.java) { lookUp() }
        clock += 1
        answers += Answer(200, """{"instrumental":true}""")
        assertEquals(SyncedLookup.Instrumental, lookUp())
        assertEquals(2, requests.size)
    }

    @Test fun retryAfterReadsBothFormsAndPausesStayBounded() {
        assertEquals(120_000L, retryAfterMs("120", WALL))
        assertEquals(30_000L, retryAfterMs("Tue, 14 Nov 2023 22:14:00 GMT", WALL))
        assertEquals(0L, retryAfterMs("Tue, 14 Nov 2023 22:00:00 GMT", WALL))
        assertEquals(MAX_PAUSE_MS, retryAfterMs("99999999999999999999", WALL))
        assertNull(retryAfterMs("soon", WALL))
        assertNull(retryAfterMs(null, WALL))
        assertEquals(60_000L, lrclibPauseMs(null, 0.0))
        assertEquals(1_000L, lrclibPauseMs(0, 0.0))
        assertEquals(11_500L, lrclibPauseMs(10_000, 0.5))
        assertEquals(MAX_PAUSE_MS, lrclibPauseMs(10 * MAX_PAUSE_MS, 0.0))
    }

    @Test fun theUserAgentNamesMuonsVersionWhenItHasOne() {
        assertEquals("Muon/0.3.1-canary.7 (https://github.com/averylicious/muon)", lrclibUserAgent("0.3.1-canary.7"))
        for (unusable in listOf(null, "", "  ", "1.0 beta", "1.0-ä")) {
            assertEquals("Muon (https://github.com/averylicious/muon)", lrclibUserAgent(unusable))
        }
    }

    @Test fun aSavedCopyReadsTheCacheWithoutAskingLrclib() {
        cache.write(syncedLyricsKey("Song", "Artist", 200), SyncedLookup.Found("[00:01.00]Hi"), cache.generation)
        assertEquals(SyncedLookup.Found("[00:01.00]Hi"), lookUpThroughCache(online = false))
        assertEquals(SyncedLookup.Found("[00:01.00]Hi"), lookUpThroughCache())
        assertTrue(requests.isEmpty())
    }

    @Test fun anUncachedSavedCopyAsksNothing() {
        assertNull(lookUpThroughCache(online = false))
        assertTrue(requests.isEmpty())
    }

    @Test fun aMissIsCachedSoTheNextOpenAsksNothing() {
        answers += Answer(404)
        answers += Answer(200, "[]")
        assertEquals(SyncedLookup.Missing, lookUpThroughCache())
        assertEquals(SyncedLookup.Missing, lookUpThroughCache())
        assertEquals(2, requests.size)
    }

    @Test fun anInstrumentalAnswerIsCached() {
        answers += Answer(200, """{"instrumental":true}""")
        assertEquals(SyncedLookup.Instrumental, lookUpThroughCache())
        assertEquals(SyncedLookup.Instrumental, lookUpThroughCache())
        assertEquals(1, requests.size)
    }

    @Test fun aThrottledLookupIsNotCachedAsAMiss() {
        answers += Answer(429, retryAfter = "5")
        assertThrows(LrclibBusy::class.java) { lookUpThroughCache() }
        assertNull(lookUpThroughCache(online = false))
    }

    private companion object {
        const val AGENT = "Muon/1.2.3 (https://github.com/averylicious/muon)"
        /** Tue, 14 Nov 2023 22:13:30 GMT. */
        const val WALL = 1_700_000_010_000L
    }
}
