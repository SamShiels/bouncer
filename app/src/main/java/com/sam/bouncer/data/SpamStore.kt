package com.sam.bouncer.data

import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * In-memory verdict engine. CallScreeningService has roughly two seconds to
 * answer before the system cancels screening, so every lookup here is an
 * in-memory set operation — no Room queries, no network, no disk.
 *
 * The sets are rebuilt (atomically swapped as immutable copies) whenever a
 * feed sync (including the community snapshot), a user block change, or a
 * temporary allow expires.
 *
 * Indexing:
 *  - feed data: exact match on stored digits only (no prefix matching, so a
 *    partially known number can never block a real person);
 *  - user blocks and temporary allows are indexed under both the stored form
 *    and its international expansion, so "011 123 4567" also blocks a call
 *    arriving as "+27 11 123 4567".
 *
 * Cold start: the database read that fills the sets is background-only —
 * a synchronous Room query on the main thread is an exception, not a delay.
 * A process killed by the OS (screen lock, low memory) cold-starts with the
 * sets empty; until [preload] lands, [verdict] degrades to "let it ring"
 * instead of touching the database.
 */
class SpamStore(
    private val db: BouncerDatabase,
    private val settings: SettingsRepo,
    private val scope: CoroutineScope,
) {
    data class Verdict(val blocked: Boolean, val reason: String?, val communityCount: Int? = null) {
        companion object {
            val PASS = Verdict(false, null)
        }
    }

    /**
     * [Verdict.communityCount] is non-null when the number is in the
     * community snapshot (and community reporting is on): the report count.
     * A blocked verdict carries it too; the screening service shows the
     * warning overlay only for non-blocked verdicts.
     */

    private val Reason = mapOf(
        "user" to "Your block list",
        "feed" to "Known spam number",
        "premium" to "Premium-rate number",
    )

    @Volatile private var feed: Set<String> = emptySet()
    @Volatile private var user: Set<String> = emptySet()
    @Volatile private var temp: Map<String, Long> = emptyMap()
    /**
     * Community counts indexed like feed rows (stored form plus
     * international expansion): form → report count. Feeds the community
     * tier of [verdict] — label and warning overlay, or a block, depending
     * on the community action setting.
     */
    @Volatile private var community: Map<String, Int> = emptyMap()
    @Volatile private var loaded = false

    /** True once the sets have been read from the database. */
    val isLoaded: Boolean get() = loaded

    /**
     * Origins whose rows participate in verdicts right now. Disabling a
     * list keeps its rows in the DB (re-enabling is instant and works
     * offline) but removes it from the in-memory sets.
     */
    private fun activeOrigins(): Set<String> {
        val s = settings.current
        val o = LinkedHashSet<String>()
        if (s.callShieldEnabled) o += SpamEntry.ORIGIN_CALLSHIELD
        for (f in s.feeds) if (f.enabled) o += f.id
        return o
    }

    /**
     * Feed rows from active origins, indexed the same way as user blocks
     * (stored form plus international expansion). Both forms are complete
     * numbers, so the no-prefix-matching guarantee still holds.
     */
    private fun activeFeedNumbers(rows: List<SpamEntry>): Set<String> =
        rows.filter { it.origin in activeOrigins() }.flatMap { indexForms(it.number) }.toHashSet()

    /**
     * Indexing forms for a stored number: the cleaned digits plus, for a
     * 10-digit national number with a leading 0, the South African
     * international form ("011…" → "2711…"). Cleaning here makes stale rows
     * (e.g. from an older version that stored spaced numbers) match and
     * delete correctly.
     */
    private fun indexForms(raw: String): Set<String> {
        val digits = NumberNormalizer.clean(raw)
        if (digits.isEmpty()) return emptySet()
        val s = mutableSetOf(digits)
        if (digits.length == 10 && digits.startsWith("0")) s += "27" + digits.drop(1)
        return s
    }

    /**
     * Start (or confirm) the background load of the sets from the database.
     * Always runs on a background dispatcher: a synchronous Room query on
     * the main thread is an exception, not a delay. Idempotent — concurrent
     * calls collapse into one load. On the main thread the load is merely
     * in flight: [isLoaded] stays false until it lands, and callers that
     * cannot wait get a degraded [verdict] (see [verdict]) instead of a
     * crash. A failed load is logged and leaves the store unloaded —
     * verdicts stay open ("let it ring") rather than taking the process
     * down; the next [rebuild] or [preload] retries.
     */
    fun preload() {
        if (loaded) return
        scope.launch(Dispatchers.IO) {
            runCatching { loadNow() }
                .onFailure { Log.e(TAG, "preload failed; verdicts stay open until next rebuild", it) }
        }
    }

    /** Synchronous read; only ever runs off the main thread (see [preload]). */
    private fun loadNow() {
        synchronized(this) {
            if (loaded) return
            val rows = db.spamDao().allSync()
            feed = activeFeedNumbers(rows)
            user = db.userBlockDao().allSync().flatMap { indexForms(it.number) }.toHashSet()
            val now = System.currentTimeMillis()
            val t = mutableMapOf<String, Long>()
            for (a in db.tempAllowDao().allSync()) {
                if (a.expiresAt <= now) continue
                for (f in indexForms(a.number)) t[f] = a.expiresAt
            }
            temp = t
            community = communityCounts(rows)
            loaded = true
        }
    }

    /** Community rows → form-indexed max report count (see [community]). */
    private fun communityCounts(rows: List<SpamEntry>): Map<String, Int> {
        val m = mutableMapOf<String, Int>()
        for (r in rows) {
            if (r.origin != SpamEntry.ORIGIN_COMMUNITY) continue
            for (f in indexForms(r.number)) {
                if (r.reports > (m[f] ?: 0)) m[f] = r.reports
            }
        }
        return m.toMap()
    }

    /** Background rebuild; also called after every mutation. */
    suspend fun rebuild() {
        val rows = db.spamDao().all()
        val f = activeFeedNumbers(rows)
        val u = db.userBlockDao().all().flatMap { indexForms(it.number) }.toHashSet()
        val now = System.currentTimeMillis()
        db.tempAllowDao().purge(now)
        val t = mutableMapOf<String, Long>()
        for (a in db.tempAllowDao().all()) {
            for (f2 in indexForms(a.number)) t[f2] = a.expiresAt
        }
        feed = f
        user = u
        temp = t
        community = communityCounts(rows)
        loaded = true
    }

    /**
     * Verdict precedence:
     *  1. emergency floor — never blocked, nothing else runs
     *  2. user block — always wins (it is explicit and personal)
     *  3. temporary allow — beats downloaded data and prefix rules, loses to user blocks
     *  4. spam feed — exact match on known spam numbers
     *  5. premium-rate prefix rule — SA toll ranges, when enabled
     *  6. community — last word; the action follows the community setting:
     *     "warn" (default) never blocks — at the label threshold the log
     *     row carries "Suspected spam (N community reports)", and the count
     *     is reported in [Verdict.communityCount] for the warning overlay;
     *     "block above" blocks when the count is above the block threshold
     *     (and labels between the two thresholds); "block all" blocks every
     *     number in the snapshot ("Community block (N …)").
     */
    fun verdict(handle: String?, deviceCountry: String?): Verdict {
        if (!loaded) {
            // Cold store: the process may have been killed and restarted by
            // the OS, and the background load has not landed yet. A
            // synchronous read here would throw on the main thread, so this
            // one call rings while the load runs; every call after the load
            // lands is fully protected.
            preload()
            return Verdict.PASS
        }
        val cands = NumberNormalizer.candidates(handle, deviceCountry)
        if (cands.isEmpty()) return Verdict.PASS
        if (NumberNormalizer.isEmergency(handle)) return Verdict.PASS

        for (c in cands) if (c in user) return Verdict(true, Reason["user"])
        val now = System.currentTimeMillis()
        for (c in cands) if (temp[c]?.let { it > now } == true) return Verdict.PASS
        for (c in cands) if (c in feed) return Verdict(true, Reason["feed"])
        val s = settings.current
        if (s.premiumRules) {
            for (c in cands) if (PrefixRules.isPremium(c)) return Verdict(true, Reason["premium"])
        }
        if (s.communityEnabled) {
            var n = 0
            for (c in cands) n = maxOf(n, community[c] ?: 0)
            if (n > 0) {
                val block = when (s.communityAction) {
                    AppSettings.COMMUNITY_ACTION_BLOCK_ALL -> true
                    AppSettings.COMMUNITY_ACTION_BLOCK_ABOVE -> n > s.communityBlockThreshold
                    else -> false
                }
                if (block) return Verdict(true, communityBlockReason(n), n)
                if (n >= s.communityThreshold) return Verdict(false, "Suspected spam ($n community reports)", n)
                // Below the label threshold: no label, but the count is
                // reported so the warning overlay can still show it.
                return Verdict(false, null, n)
            }
        }
        return Verdict.PASS
    }

    /** Block reason for a community match, distinct from the user's own block list. */
    private fun communityBlockReason(n: Int) =
        if (n == 1) "Community block (1 community report)" else "Community block ($n community reports)"

    /**
     * One-way migration for rows written before country-aware storage:
     * rewrites user-block and temp-allow rows that match [country]'s
     * national convention to international form ("0871234567" →
     * "27871234567"), so every screen shows one consistent form. The
     * number is the primary key, hence delete-then-insert. Conservative:
     * a row is touched only when
     * [NumberNormalizer.nationalToInternational] can prove it is national
     * form — already-international rows and ambiguous ones are left
     * alone, so the pass is idempotent. Returns rows rewritten.
     */
    suspend fun migrateNumberForms(country: String?): Int {
        var changed = 0
        for (b in db.userBlockDao().all()) {
            val n = NumberNormalizer.clean(b.number)
            val m = NumberNormalizer.nationalToInternational(n, country)
            if (m != null && m != n) {
                db.userBlockDao().delete(n)
                db.userBlockDao().upsert(b.copy(number = m))
                changed++
            }
        }
        for (a in db.tempAllowDao().all()) {
            val n = NumberNormalizer.clean(a.number)
            val m = NumberNormalizer.nationalToInternational(n, country)
            if (m != null && m != n) {
                db.tempAllowDao().delete(n)
                db.tempAllowDao().upsert(a.copy(number = m))
                changed++
            }
        }
        if (changed > 0) rebuild()
        return changed
    }

    // ---- mutations (each persists then refreshes the in-memory copy) ----

    /**
     * Add a number to the personal block list. [country] (ISO) canonicalizes
     * national input to international form before storing ("07700900123"
     * with "GB" → "447700900123"); null stores the cleaned digits as typed.
     * Leading '+' is already international and passes through unchanged.
     * Emergency numbers are refused.
     */
    suspend fun addUserBlock(number: String, note: String, country: String? = null) {
        val n = NumberNormalizer.clean(number)
        if (n.isEmpty()) return
        if (NumberNormalizer.isEmergency(n)) return
        db.userBlockDao().upsert(UserBlock(NumberNormalizer.international(number, country), note, System.currentTimeMillis()))
        user = db.userBlockDao().all().flatMap { indexForms(it.number) }.toHashSet()
    }

    suspend fun removeUserBlock(number: String) {
        val n = NumberNormalizer.clean(number)
        db.userBlockDao().delete(n)
        user = db.userBlockDao().all().flatMap { indexForms(it.number) }.toHashSet()
    }

    /**
     * Temporarily allow a number for [durationMs] (false-positive escape
     * hatch). [country] canonicalizes exactly like [addUserBlock]; null
     * stores the cleaned digits as typed.
     */
    suspend fun tempAllow(number: String, durationMs: Long, country: String? = null) {
        val n = NumberNormalizer.clean(number)
        if (n.isEmpty()) return
        val expires = System.currentTimeMillis() + durationMs
        db.tempAllowDao().upsert(TempAllow(NumberNormalizer.international(number, country), expires))
        db.tempAllowDao().purge(System.currentTimeMillis())
        val t = mutableMapOf<String, Long>()
        for (a in db.tempAllowDao().all()) {
            for (f in indexForms(a.number)) t[f] = a.expiresAt
        }
        temp = t
    }

    suspend fun feedSynced(origin: String, entries: List<SpamEntry>) {
        db.spamDao().deleteByOrigin(origin)
        db.spamDao().insertAll(entries.map { it.copy(origin = origin) })
        val rows = db.spamDao().all()
        feed = activeFeedNumbers(rows)
        // Only a community sync changes community rows; everything else
        // leaves the counts map untouched.
        if (origin == SpamEntry.ORIGIN_COMMUNITY) community = communityCounts(rows)
    }

    companion object {
        private const val TAG = "SpamStore"
    }
}
