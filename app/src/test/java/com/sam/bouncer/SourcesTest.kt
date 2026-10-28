package com.sam.bouncer

import com.sam.bouncer.data.SpamEntry
import com.sam.bouncer.data.sources.CallShieldSource
import com.sam.bouncer.data.sources.FeedFetcher
import com.sam.bouncer.data.sources.FetchResult
import com.sam.bouncer.data.sources.SeedLoader
import com.sam.bouncer.data.sources.UrlSource
import kotlinx.coroutines.runBlocking
import okio.BufferedSource
import okio.Buffer
import okio.buffer
import okio.source
import java.nio.charset.StandardCharsets
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import okhttp3.RequestBody

class SourcesTest {

    /** Stub fetcher: canned response per URL (and per url|method if given). */
    class FakeFetcher(
        private val responses: Map<String, FetchResult>,
        private val methodResponses: Map<String, FetchResult> = emptyMap(),
    ) : FeedFetcher {
        var lastHeaders: Map<String, String> = emptyMap()
        var lastMethod = ""
        var calls = 0
        override fun invoke(url: String, method: String, body: RequestBody?, headers: Map<String, String>): FetchResult {
            calls++
            lastHeaders = headers
            lastMethod = method
            return methodResponses["$url|$method"] ?: responses[url] ?: FetchResult(false, 404, emptyMap(), Buffer())
        }
    }

    /** Streams the text like a network body (empty buffer until read),
     * not a pre-populated Buffer. */
    private fun body(text: String): BufferedSource =
        Buffer().apply { writeString(text, StandardCharsets.UTF_8) }.inputStream().source().buffer()

    // ---------- CallShield ----------

    private val callShieldUrl =
        "https://raw.githubusercontent.com/SysAdminDoc/CallShield/master/data/spam_numbers.json"

    @Test
    fun `callshield version check uses a Range read`() = runBlocking {
        val fetcher = FakeFetcher(mapOf(
            callShieldUrl to FetchResult(true, 206, emptyMap(), body("""{"version": 55,"updated":"2026-10-10","numbers":["""")),
        ))
        val source = CallShieldSource(fetcher)
        assertEquals("55", source.latestVersion())
        assertEquals("bytes=0-511", fetcher.lastHeaders["Range"])
        assertEquals(1, fetcher.calls)
    }

    @Test
    fun `callshield version check returns null on hard failure`() = runBlocking {
        val fetcher = FakeFetcher(mapOf(callShieldUrl to FetchResult(false, 404, emptyMap(), Buffer())))
        assertNull(CallShieldSource(fetcher).latestVersion())
    }

    @Test
    fun `callshield version falls back to HEAD etag when range is broken`() = runBlocking {
        val fetcher = FakeFetcher(
            responses = mapOf(callShieldUrl to FetchResult(false, 403, emptyMap(), Buffer())),
            methodResponses = mapOf("$callShieldUrl|HEAD" to FetchResult(true, 200, mapOf("ETag" to "\"abc123\""), Buffer())),
        )
        assertEquals("abc123", CallShieldSource(fetcher).latestVersion())
        assertEquals("HEAD", fetcher.lastMethod)
        assertEquals(2, fetcher.calls)
    }

    @Test
    fun `callshield streaming parse extracts numbers and filters`() = runBlocking {
        val pad = "x".repeat(300)
        val json = """
            {
              "version": 55,
              "updated": "2026-10-10",
              "numbers": [
                {"number": "+15551234567", "type": "robocall", "reports": 42},
                {"number": "+18887654321", "type": "scam", "reports": 7},
                {"number": "123", "type": "robocall", "reports": 1},
                {"number": "+1911", "type": "robocall", "reports": 1},
                {"number": "", "type": "robocall", "reports": 1},
                {"number": "+441234567890", "type": "scam", "reports": 3, "extra": {"ignored": true, "pad": "$pad"}}
              ]
            }
        """.trimIndent()
        val fetcher = FakeFetcher(mapOf(callShieldUrl to FetchResult(true, 200, emptyMap(), body(json))))
        val entries = CallShieldSource(fetcher).fetchAllWithVersion().entries
        val numbers = entries.map { it.number }.toSet()
        assertEquals(setOf("15551234567", "18887654321", "441234567890"), numbers)
        assertTrue(entries.all { it.origin == "callshield" })
        val byNumber = entries.associateBy { it.number }
        assertEquals("robocall", byNumber["15551234567"]?.type)
        assertEquals(42, byNumber["15551234567"]?.reports)
    }

    @Test
    fun `callshield fetch failure throws`() = runBlocking {
        val fetcher = FakeFetcher(mapOf(callShieldUrl to FetchResult(false, 500, emptyMap(), Buffer())))
        val failed = try {
            CallShieldSource(fetcher).fetchAllWithVersion()
            null
        } catch (e: Exception) {
            e
        }
        assertTrue(failed is java.io.IOException)
    }

    @Test
    fun `callshield full fetch recovers version from its own body`() = runBlocking {
        val json = """{"version": 56, "updated": "2026-10-28", "numbers": [{"number": "+15551234567", "type": "robocall", "reports": 1}]}"""
        val fetcher = FakeFetcher(mapOf(callShieldUrl to FetchResult(true, 200, emptyMap(), body(json))))
        val f = CallShieldSource(fetcher).fetchAllWithVersion()
        assertEquals("56", f.version)
        assertEquals(listOf("15551234567"), f.entries.map { it.number })
        assertEquals(1, fetcher.calls) // one request, no second download
    }

    // ---------- UrlSource ----------

    @Test
    fun `url source version from ETag`() = runBlocking {
        val fetcher = FakeFetcher(mapOf(
            "https://example.com/sa-list.txt" to FetchResult(true, 200, mapOf("ETag" to "\"v9\""), body("10111")),
        ))
        val source = UrlSource("custom", "https://example.com/sa-list.txt", fetcher)
        assertEquals("\"v9\"", source.latestVersion())
    }

    @Test
    fun `url source version falls back to Last-Modified`() = runBlocking {
        val fetcher = FakeFetcher(mapOf(
            "https://example.com/sa-list.txt" to FetchResult(true, 200, mapOf("Last-Modified" to "Thu, 1 Oct 2026 00:00:00 GMT"), body("")),
        ))
        assertEquals("Thu, 1 Oct 2026 00:00:00 GMT", UrlSource("custom", "https://example.com/sa-list.txt", fetcher).latestVersion())
    }

    @Test
    fun `url source version null when unreachable`() = runBlocking {
        val fetcher = FakeFetcher(mapOf("https://dead.example/x" to FetchResult(false, 404, emptyMap(), Buffer())))
        assertNull(UrlSource("custom", "https://dead.example/x", fetcher).latestVersion())
    }

    @Test
    fun `url source full fetch reports etag from the same response`() = runBlocking {
        val fetcher = FakeFetcher(mapOf(
            "https://example.com/sa-list.txt" to FetchResult(true, 200, mapOf("ETag" to "\"v9\""), body("082 111 2222")),
        ))
        val f = UrlSource("custom", "https://example.com/sa-list.txt", fetcher).fetchAllWithVersion()
        assertEquals("v9", f.version)
        assertEquals(listOf("0821112222"), f.entries.map { it.number })
    }

    @Test
    fun `text feed parses lines comments and csv notes`() {
        val text = """
            # SA community spam list
            +27 82 111 2222
            083 999 8888,telemarketing
            # another comment
            011 123 0000

            911
        """.trimIndent()
        val entries = UrlSource.parseFeed(body(text), "custom")
        val numbers = entries.map { it.number }.toSet()
        assertEquals(setOf("27821112222", "0839998888", "0111230000"), numbers)
        assertTrue(entries.all { it.origin == "custom" })
    }

    @Test
    fun `json feed parses string arrays`() {
        val json = """["27821112222", "011 123 0000", "911"]"""
        val numbers = UrlSource.parseFeed(body(json), "custom").map { it.number }.toSet()
        assertEquals(setOf("27821112222", "0111230000"), numbers)
    }

    @Test
    fun `json feed parses object arrays and dedupes`() {
        val json = """
            [
              {"number": "+27821112222", "note": "robocall"},
              {"phone": "27821112222"},
              {"handle": "tel:+27839998888"},
              {"unknown": "x"}
            ]
        """.trimIndent()
        val numbers = UrlSource.parseFeed(body(json), "custom").map { it.number }.toSet()
        assertEquals(setOf("27821112222", "27839998888"), numbers)
    }

    @Test
    fun `feed parse rejects emergency and malformed numbers`() {
        val entries = UrlSource.parseFeed(body("911\n112\n10111\n12\nabc\n"), "custom")
        assertTrue(entries.isEmpty())
    }

    // ---------- SeedLoader ----------

    @Test
    fun `seed parse reads parallel arrays`() {
        val json = """
            {
              "version": "55",
              "updated": "2026-10-10",
              "source": "callshield",
              "numbers": ["+15551234567", "011 123 4567", "911"],
              "types": ["robocall", "scam", "robocall"],
              "reports": [42, 7, 1]
            }
        """.trimIndent()
        val seed = SeedLoader().parse(json)
        assertEquals("55", seed.version)
        assertEquals("2026-10-10", seed.updated)
        assertEquals("callshield", seed.source)
        val byNumber = seed.entries.associateBy { it.number }
        assertEquals(setOf("15551234567", "0111234567"), byNumber.keys)
        assertEquals("robocall", byNumber["15551234567"]?.type)
        assertEquals(42, byNumber["15551234567"]?.reports)
        // emergency entry filtered out
        assertTrue(byNumber.keys.none { it == "10111" || it == "911" || it == "112" })
    }

    @Test
    fun `seed parse tolerates missing type and report entries`() {
        val json = """{"version": "1", "numbers": ["15551234567", "15559999999"], "types": ["robocall"], "reports": [1]}"""
        val seed = SeedLoader().parse(json)
        assertEquals(2, seed.entries.size)
        val byNumber = seed.entries.associateBy { it.number }
        assertEquals("spam", byNumber["15559999999"]?.type)
        assertEquals(1, byNumber["15559999999"]?.reports)
    }
}
