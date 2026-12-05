package com.sam.bouncer.data.sources

import com.sam.bouncer.data.NumberNormalizer
import com.sam.bouncer.data.SpamEntry
import com.squareup.moshi.JsonReader
import java.io.IOException
import java.nio.charset.StandardCharsets
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okio.Buffer
import okio.BufferedSource

/** A pluggable provider of spam numbers. */
interface SpamSource {
    /** Stable id; also used as the spam_entry.origin. */
    val id: String
    val displayName: String

    /**
     * Cheap check for "did the feed change?". Returns a version token
     * (for CallShield the integer version, for custom feeds an ETag or
     * Last-Modified header), or null if the check failed or the server
     * gives no version — in that case [fetchAllWithVersion] runs.
     *
     * [local] is the version token the app stored from the last sync.
     * Sources may use it to make the check conditional (the community
     * snapshot sends `If-None-Match` and treats a 304 as "unchanged");
     * sources without conditional support ignore it.
     */
    suspend fun latestVersion(local: String? = null): String?

    /**
     * Full snapshot plus a version token derived from the same response,
     * so a failed version check never triggers a second download.
     * Throws on network/parse failure.
     */
    suspend fun fetchAllWithVersion(): FetchWithVersion
}

data class FetchWithVersion(
    val entries: List<SpamEntry>,
    val version: String?,
)

data class FetchResult(
    val ok: Boolean,
    val code: Int,
    val headers: Map<String, String>,
    val body: BufferedSource,
)

/** Fetcher abstraction so JVM unit tests can stub network I/O. */
fun interface FeedFetcher {
    operator fun invoke(url: String, method: String, body: RequestBody?, headers: Map<String, String>): FetchResult
}

/** Plain OkHttp-based fetcher. */
class HttpFeedFetcher(private val client: OkHttpClient) : FeedFetcher {
    override fun invoke(url: String, method: String, body: RequestBody?, headers: Map<String, String>): FetchResult {
        val builder = Request.Builder().url(url)
        headers.forEach { (k, v) -> builder.header(k, v) }
        builder.method(method, body)
        val response = client.newCall(builder.build()).execute()
        // Single-valued header view (first value wins) — enough for ETag /
        // Last-Modified and the CallShield version read.
        val single = response.headers.names().associateWith { response.header(it) ?: "" }
        // 204/304 responses carry no body; hand back an empty source so
        // conditional checks (If-None-Match) can inspect the status.
        val body = response.body?.source()
            ?: if (response.code == 204 || response.code == 304) okio.Buffer()
            else throw IOException("empty response body")
        return FetchResult(
            ok = response.isSuccessful,
            code = response.code,
            headers = single,
            body = body,
        )
    }
}

/**
 * CallShield community spam database (MIT license).
 * https://github.com/SysAdminDoc/CallShield — 51k+ numbers derived from US
 * FCC/FTC complaint data, PhoneBlock and community reports.
 *
 * The endpoint is a single JSON document with a top-level "version". The
 * update check is a 512-byte HTTP Range read; if the network path breaks
 * Range requests (some proxies/CDNs), it falls back to the ETag from a
 * HEAD. The ~50MB file is only downloaded when the version changes, and
 * parsed as a stream so memory stays flat.
 */
class CallShieldSource(private val fetch: FeedFetcher) : SpamSource {
    override val id = "callshield"
    override val displayName = "CallShield community DB"
    val url = "https://raw.githubusercontent.com/SysAdminDoc/CallShield/master/data/spam_numbers.json"

    // `local` is ignored: the Range read is already cheap enough.
    override suspend fun latestVersion(local: String?): String? = withContext(Dispatchers.IO) {
        // Normal path: 512-byte Range read, parse the "version" field.
        // (Read from the stream itself: a fresh network body's internal
        // buffer is empty until bytes are requested.)
        val r = fetch(url, "GET", null, mapOf("Range" to "bytes=0-511"))
        if (r.ok || r.code == 206) {
            val head = Buffer()
            r.body.read(head, 512L)
            Regex("\"version\"\\s*:\\s*(\\d+)").find(head.readUtf8())?.groupValues?.get(1)
                ?.let { return@withContext it }
        }
        // Range broken by the network path: ETag from a HEAD (no body
        // transferred) still identifies the content.
        val h = fetch(url, "HEAD", null, emptyMap())
        if (!h.ok) return@withContext null
        (h.headers["ETag"] ?: h.headers["Last-Modified"])?.removeSurrounding("\"")
    }

    override suspend fun fetchAllWithVersion(): FetchWithVersion = withContext(Dispatchers.IO) {
        val r = fetch(url, "GET", null, emptyMap())
        if (!r.ok) throw IOException("CallShield fetch failed: HTTP ${r.code}")
        // Recover the version from the first 512 bytes. The read above may
        // also leave later bytes in the body's internal buffer (upstream
        // delivers whole chunks), so swap the head back to the front —
        // no second download, document order preserved.
        val head = Buffer()
        r.body.read(head, 512L)
        val version = Regex("\"version\"\\s*:\\s*(\\d+)").find(head.clone().readUtf8())?.groupValues?.get(1)
            ?: r.headers["ETag"]?.removeSurrounding("\"")
        val buf = r.body.buffer()
        val tail = Buffer().apply { writeAll(buf) }
        buf.writeAll(head)
        buf.writeAll(tail)
        FetchWithVersion(parseCallShield(r.body), version)
    }

    companion object {
        /** Streaming parser: only number/type/reports of each entry are retained. */
        fun parseCallShield(src: BufferedSource): List<SpamEntry> {
            val json = JsonReader.of(src)
            val out = mutableListOf<SpamEntry>()
            json.beginObject()
            while (json.hasNext()) {
                when (json.nextName()) {
                    "numbers" -> {
                        json.beginArray()
                        while (json.hasNext()) {
                            json.beginObject()
                            var number: String? = null
                            var type = "spam"
                            var reports = 1
                            while (json.hasNext()) {
                                when (json.nextName()) {
                                    "number" -> number = json.nextString()
                                    "type" -> type = json.nextString()
                                    "reports" -> reports = json.nextInt()
                                    else -> json.skipValue()
                                }
                            }
                            json.endObject()
                            val digits = number?.filter { it.isDigit() }
                            if (digits != null && digits.length in 6..15 && digits !in NumberNormalizer.EMERGENCY) {
                                out += SpamEntry(digits, type, reports, SpamEntry.ORIGIN_CALLSHIELD)
                            }
                        }
                        json.endArray()
                    }
                    else -> json.skipValue()
                }
            }
            json.endObject()
            return out
        }
    }
}

/**
 * A user-configurable community feed: any URL serving a plain-text list
 * (one number per line, `#` comments, optional `number,note` CSV) or JSON
 * (array of strings, or array of objects with a "number" field).
 *
 * This is the hook for regional lists — point it at any community list
 * (gist, GitHub raw, anything static) and it syncs like any other feed.
 */
class UrlSource(
    val feedId: String,
    val url: String,
    private val fetch: FeedFetcher,
    name: String = "Custom feed",
) : SpamSource {
    override val id: String get() = feedId
    override val displayName = name

    // `local` is ignored: a plain GET is the whole feed (small by nature).
    override suspend fun latestVersion(local: String?): String? = withContext(Dispatchers.IO) {
        val r = fetch(url, "GET", null, emptyMap())
        if (!r.ok) return@withContext null
        r.headers["ETag"] ?: r.headers["Last-Modified"]
    }

    override suspend fun fetchAllWithVersion(): FetchWithVersion = withContext(Dispatchers.IO) {
        val r = fetch(url, "GET", null, emptyMap())
        if (!r.ok) throw IOException("Feed fetch failed: HTTP ${r.code}")
        val version = r.headers["ETag"]?.removeSurrounding("\"") ?: r.headers["Last-Modified"]
        FetchWithVersion(parseFeed(r.body, id), version)
    }

    companion object {
        fun parseFeed(src: BufferedSource, origin: String): List<SpamEntry> {
            val text = src.readUtf8()
            val trimmed = text.trimStart()
            return if (trimmed.startsWith("[") || trimmed.startsWith("{")) {
                parseJsonFeed(text, origin)
            } else {
                parseTextFeed(text, origin)
            }
        }

        private fun parseJsonFeed(text: String, origin: String): List<SpamEntry> {
            val json = JsonReader.of(Buffer().apply { writeString(text, StandardCharsets.UTF_8) })
            val out = mutableListOf<SpamEntry>()
            json.beginArray()
            while (json.hasNext()) {
                if (json.peek() == JsonReader.Token.STRING) {
                    maybeAdd(out, json.nextString(), origin)
                } else {
                    json.beginObject()
                    var number: String? = null
                    while (json.hasNext()) {
                        when (json.nextName()) {
                            "number", "phone", "handle" -> number = json.nextString()
                            else -> json.skipValue()
                        }
                    }
                    json.endObject()
                    maybeAdd(out, number, origin)
                }
            }
            json.endArray()
            return out
        }

        private fun parseTextFeed(text: String, origin: String): List<SpamEntry> {
            val out = mutableListOf<SpamEntry>()
            for (line in text.lineSequence()) {
                val l = line.trim()
                if (l.isEmpty() || l.startsWith("#") || l.startsWith("//")) continue
                maybeAdd(out, l.substringBefore(',').trim(), origin)
            }
            return out
        }

        private fun maybeAdd(out: MutableList<SpamEntry>, raw: String?, origin: String) {
            if (raw.isNullOrBlank()) return
            val digits = NumberNormalizer.clean(raw)
            if (digits.length in 6..15 && digits !in NumberNormalizer.EMERGENCY) {
                if (out.none { it.number == digits }) out += SpamEntry(digits, "spam", 1, origin)
            }
        }
    }
}

/** Bundled offline seed (assets/spam_seed.json): blocking works from first install. */
data class Seed(
    val version: String?,
    val updated: String?,
    val source: String,
    val entries: List<SpamEntry>,
)

class SeedLoader {
    /** [origin] is the spam_entry origin for every entry (the bundled seeds use the list's own id). */
    fun parse(json: String, origin: String = SpamEntry.ORIGIN_CALLSHIELD): Seed {
        val r = JsonReader.of(Buffer().apply { writeString(json, StandardCharsets.UTF_8) })
        r.beginObject()
        var version: String? = null
        var updated: String? = null
        var source = ""
        var numbers: List<String> = emptyList()
        var types: List<String> = emptyList()
        var reports: List<Int> = emptyList()
        while (r.hasNext()) {
            when (r.nextName()) {
                "version" -> version = r.nextString()
                "updated" -> updated = r.nextString()
                "source" -> source = r.nextString()
                "numbers" -> numbers = readStringArray(r)
                "types" -> types = readStringArray(r)
                "reports" -> reports = readIntArray(r)
                else -> r.skipValue()
            }
        }
        r.endObject()
        val entries = numbers.mapIndexedNotNull { i, n ->
            val digits = n.filter { it.isDigit() }
            if (digits.length !in 6..15 || digits in NumberNormalizer.EMERGENCY) null
            else SpamEntry(digits, types.getOrNull(i) ?: "spam", reports.getOrNull(i) ?: 1, origin)
        }
        return Seed(version, updated, source, entries)
    }

    private fun readStringArray(r: JsonReader): List<String> {
        r.beginArray()
        val out = mutableListOf<String>()
        while (r.hasNext()) out.add(r.nextString())
        r.endArray()
        return out
    }

    private fun readIntArray(r: JsonReader): List<Int> {
        r.beginArray()
        val out = mutableListOf<Int>()
        while (r.hasNext()) out.add(r.nextInt())
        r.endArray()
        return out
    }
}
