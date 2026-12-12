package com.sam.bouncer

import com.sam.bouncer.data.sources.FeedFetcher
import com.sam.bouncer.data.sources.FetchResult
import com.sam.bouncer.data.sources.SnapshotSource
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

    // ---------- SnapshotSource ----------

    // P-256 key derived from the fixed 0x0102…0020 seed — the same key as
    // SnapshotVerifierTest's V2_PUB (one generator, shared vectors). The
    // signature is ASN.1 DER base64'd, exactly as the server emits in
    // X-Sig.
    private val SNAP_PUB = "04515c3d6eb9e396b904d3feca7f54fdcd0cc1e997bf375dca515ad0a6c3b4035f4536be3a50f318fbf9a5475902a221502bef0d57e08c53b2cc0a56f17d9f9354"
    private val SNAP_SIG_B64 = "MEUCIQDogoGbPwpeQUhmaW3iIPsaw5GqjFrKfKVlbm78GRPvfAIgbHL0jNbU74/BGaMH29d6MyLu0gY/sRnZGGmKw24cDGI="
    private val SNAP_BODY =
        """{"version":"v-test-1","generated":"2026-12-12T00:00:00Z","total_reports":9,"numbers":["27110262434","2712345678","0821234567"],"counts":[5,3,1]}"""

    @Test
    fun `snapshot source reads lower-case header names`() = runBlocking {
        // OkHttp lower-cases wire header names (HTTP/2 mandates it), while
        // the server sends X-Sig/X-Version in mixed case. The lookups must
        // be case-insensitive or every community sync fails with
        // "Snapshot has no X-Sig signature header".
        val fetcher = FakeFetcher(mapOf(
            "https://snap.example/bouncer/snapshot/latest" to FetchResult(
                true, 200,
                mapOf("x-sig" to SNAP_SIG_B64, "x-version" to "v-test-1"),
                body(SNAP_BODY),
            ),
        ))
        val source = SnapshotSource(fetcher, "https://snap.example/bouncer", SNAP_PUB)
        assertEquals("v-test-1", source.latestVersion(null))
        val f = source.fetchAllWithVersion()
        assertEquals("v-test-1", f.version)
        assertEquals(listOf("27110262434", "2712345678", "0821234567"), f.entries.map { it.number })
    }
}
