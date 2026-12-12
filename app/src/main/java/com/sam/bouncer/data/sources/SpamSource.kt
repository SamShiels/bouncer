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
     * (for user feeds an ETag or Last-Modified header), or null if the
     * check failed or the server gives no version — in that case
     * [fetchAllWithVersion] runs.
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
) {
    /**
     * Case-insensitive lookup. Header names on the wire vary in case and
     * HTTP/2 lowercases them all; callers write canonical (mixed-case)
     * names, so a case-sensitive map get would miss them.
     */
    fun header(name: String): String? =
        headers[name]
            ?: headers.entries.firstOrNull { it.key.equals(name, ignoreCase = true) }?.value
}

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
        // Last-Modified.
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
        r.header("ETag") ?: r.header("Last-Modified")
    }

    override suspend fun fetchAllWithVersion(): FetchWithVersion = withContext(Dispatchers.IO) {
        val r = fetch(url, "GET", null, emptyMap())
        if (!r.ok) throw IOException("Feed fetch failed: HTTP ${r.code}")
        val version = r.header("ETag")?.removeSurrounding("\"") ?: r.header("Last-Modified")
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
