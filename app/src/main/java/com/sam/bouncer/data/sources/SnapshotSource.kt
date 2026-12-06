package com.sam.bouncer.data.sources

import com.sam.bouncer.crypto.SnapshotVerifier
import com.sam.bouncer.data.NumberNormalizer
import com.sam.bouncer.data.SpamEntry
import com.squareup.moshi.JsonDataException
import com.squareup.moshi.JsonReader
import java.io.IOException
import java.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okio.Buffer
import okio.BufferedSource

/**
 * The community report server's signed snapshot.
 *
 * The server (server/deno) aggregates the reports the app and the
 * web form send it, then publishes one JSON document of number → report
 * counts, signed with an ECDSA (P-256) key. The app verifies the signature
 * before trusting anything: the public key is pinned here at compile time
 * ([EMBEDDED_PUBKEY]), so a re-keyed server or a tampered snapshot surfaces
 * as a visible sync error — never silent trust.
 *
 * Data from this source labels calls as "suspected spam"; it never blocks
 * (see SpamStore's verdict precedence).
 */
class SnapshotSource(
    private val fetch: FeedFetcher,
    private val baseUrl: String,
    private val publicKey: String = EMBEDDED_PUBKEY,
) : SpamSource {
    override val id = SpamEntry.ORIGIN_COMMUNITY
    override val displayName = "Bouncer community reports"

    /**
     * Version check: GET with `If-None-Match` when [local] is known.
     * 304 → returns [local]; 200 → the X-Version header; anything else
     * null (SyncWorker then falls back to a full fetch).
     */
    override suspend fun latestVersion(local: String?): String? = withContext(Dispatchers.IO) {
        val headers = if (local != null) mapOf("If-None-Match" to "\"$local\"") else emptyMap()
        val r = fetch("$baseUrl/snapshot/latest", "GET", null, headers)
        when {
            r.code == 304 && local != null -> local
            !r.ok -> null
            else -> r.headers["X-Version"]
        }
    }

    /**
     * Download + verify + parse. Throws [IOException] with a message a user
     * can act on; the sync error lands in the feeds screen.
     */
    override suspend fun fetchAllWithVersion(): FetchWithVersion = withContext(Dispatchers.IO) {
        val r = fetch("$baseUrl/snapshot/latest", "GET", null, emptyMap())
        if (!r.ok) throw IOException("Community snapshot fetch failed: HTTP ${r.code}")
        val sigB64 = r.headers["X-Sig"]
            ?: throw IOException("Snapshot has no X-Sig signature header")
        val sig = try {
            Base64.getDecoder().decode(sigB64)
        } catch (e: IllegalArgumentException) {
            throw IOException("Snapshot signature is not valid base64")
        }
        val body = r.body.readByteArray()
        if (!SnapshotVerifier.verify(publicKey, body, sig)) {
            throw IOException(
                "Snapshot signature invalid — server key does not match the embedded key " +
                    "(server re-keyed, or bytes altered in transit)",
            )
        }
        val parsed = parseSnapshot(Buffer().apply { write(body) })
        val version = r.headers["X-Version"] ?: parsed.version
        if (parsed.version != null && version != parsed.version) {
            throw IOException("Snapshot version mismatch: header says $version, body says ${parsed.version}")
        }
        FetchWithVersion(parsed.entries, version)
    }

    companion object {
        /**
         * The community server's P-256 public key, pinned at compile time
         * (130 hex chars = SEC1 uncompressed 04 ‖ x ‖ y). A server that
         * re-keys must ship a new app: a snapshot signed by any other key
         * is refused with a visible error, never silently trusted.
         *
         * Canonical production key (generated with `bouncer-server genkey`,
         * seed kept server-side as BOUNCER_SIGN_KEY, recorded in
         * keys/SECRETS.txt). The unit tests use their own fixture keypair.
         */
        const val EMBEDDED_PUBKEY = "040735fc18cae7b03757294d78a84b4451becad663657e58cf11af66933aadf314e582681ded60b8a17135529446aea0b26e905aa0e8cef3d03fc3449dd3621a07"

        data class Parsed(val version: String?, val entries: List<SpamEntry>)

        /**
         * Parses the snapshot shape: a top-level object with
         * parallel numbers[]/counts[] arrays (generated / first_seen /
         * last_seen / total_reports are metadata and are skipped). Length
         * (5–15 digits, mirroring the server's numberRe) and the emergency
         * floor are filtered exactly as for the other feeds.
         */
        fun parseSnapshot(src: BufferedSource): Parsed {
            val json = JsonReader.of(src)
            var version: String? = null
            var numbers: List<String> = emptyList()
            var counts: List<Int> = emptyList()
            try {
                json.beginObject()
                while (json.hasNext()) {
                    when (json.nextName()) {
                        "version" -> version = json.nextString()
                        "numbers" -> {
                            json.beginArray()
                            val out = mutableListOf<String>()
                            while (json.hasNext()) out.add(json.nextString())
                            json.endArray()
                            numbers = out
                        }
                        "counts" -> {
                            json.beginArray()
                            val out = mutableListOf<Int>()
                            while (json.hasNext()) out.add(json.nextLong().toInt())
                            json.endArray()
                            counts = out
                        }
                        else -> json.skipValue()
                    }
                }
                json.endObject()
            } catch (e: JsonDataException) {
                throw IOException("Snapshot JSON malformed: ${e.message}", e)
            }
            val entries = numbers.mapIndexedNotNull { i, raw ->
                val digits = NumberNormalizer.clean(raw)
                if (digits.length !in 5..15 || digits in NumberNormalizer.EMERGENCY) null
                else SpamEntry(digits, "spam", counts.getOrNull(i)?.coerceAtLeast(1) ?: 1, SpamEntry.ORIGIN_COMMUNITY)
            }
            return Parsed(version, entries)
        }
    }
}
