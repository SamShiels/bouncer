package com.sam.bouncer.data

/**
 * In-memory verdict engine. CallScreeningService has roughly two seconds to
 * answer before the system cancels screening, so every lookup here is an
 * in-memory set operation — no Room queries, no network, no disk.
 *
 * The sets are rebuilt (atomically swapped as immutable copies) whenever a
 * feed sync, the bundled seed, a user block change, or a temporary allow
 * expires.
 *
 * Indexing:
 *  - feed data: exact match on stored digits only (no prefix matching, so a
 *    partially known number can never block a real person);
 *  - user blocks and temporary allows are indexed under both the stored form
 *    and its international expansion, so "011 123 4567" also blocks a call
 *    arriving as "+27 11 123 4567".
 */
class SpamStore(
    private val db: BouncerDatabase,
    private val settings: SettingsRepo,
) {
    data class Verdict(val blocked: Boolean, val reason: String?) {
        companion object {
            val PASS = Verdict(false, null)
        }
    }

    private val Reason = mapOf(
        "user" to "Your block list",
        "feed" to "Known spam number",
        "premium" to "Premium-rate number",
    )

    @Volatile private var feed: Set<String> = emptySet()
    @Volatile private var user: Set<String> = emptySet()
    @Volatile private var temp: Map<String, Long> = emptyMap()
    @Volatile private var loaded = false

    /**
     * Origins whose rows participate in verdicts right now. Disabling a
     * list keeps its rows in the DB (re-enabling is instant and works
     * offline) but removes it from the in-memory sets.
     */
    private fun activeOrigins(): Set<String> {
        val s = settings.current
        val o = LinkedHashSet<String>()
        if (s.callShieldEnabled) o += SpamEntry.ORIGIN_CALLSHIELD
        if (s.saEnabled) o += SpamEntry.ORIGIN_SA
        for (f in s.feeds) if (f.enabled) o += f.id
        return o
    }

    /** Feed rows from active origins only. */
    private fun activeFeedNumbers(rows: List<SpamEntry>): Set<String> =
        rows.filter { it.origin in activeOrigins() }.map { it.number }.toHashSet()

    /**
     * Indexing forms for a stored number: itself plus, for a 10-digit
     * national number with a leading 0, the South African international
     * form ("011…" → "2711…").
     */
    private fun indexForms(digits: String): Set<String> {
        val s = mutableSetOf(digits)
        if (digits.length == 10 && digits.startsWith("0")) s += "27" + digits.drop(1)
        return s
    }

    /**
     * Synchronous load for the fast path. Called from the call services,
     * which may arrive before the app's background preload finished.
     * A one-time Room read of ~50k rows is tens of ms; acceptable once,
     * and never on the hot path after the preload has run.
     */
    fun ensureLoaded() {
        if (loaded) return
            synchronized(this) {
            if (loaded) return
            feed = activeFeedNumbers(db.spamDao().allSync())
            user = db.userBlockDao().allSync().flatMap { indexForms(it.number) }.toHashSet()
            val now = System.currentTimeMillis()
            val t = mutableMapOf<String, Long>()
            for (a in db.tempAllowDao().allSync()) {
                if (a.expiresAt <= now) continue
                for (f in indexForms(a.number)) t[f] = a.expiresAt
            }
            temp = t
            loaded = true
        }
    }

    /** Background rebuild; also called after every mutation. */
    suspend fun rebuild() {
        val f = activeFeedNumbers(db.spamDao().all())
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
        loaded = true
    }

    /**
     * Verdict precedence:
     *  1. emergency floor — never blocked, nothing else runs
     *  2. user block — always wins (it is explicit and personal)
     *  3. temporary allow — beats downloaded data and prefix rules, loses to user blocks
     *  4. spam feed — exact match on known spam numbers
     *  5. premium-rate prefix rule — SA toll ranges, when enabled
     */
    fun verdict(handle: String?, deviceCountry: String?): Verdict {
        ensureLoaded()
        val cands = NumberNormalizer.candidates(handle, deviceCountry)
        if (cands.isEmpty()) return Verdict.PASS
        if (NumberNormalizer.isEmergency(handle)) return Verdict.PASS

        for (c in cands) if (c in user) return Verdict(true, Reason["user"])
        val now = System.currentTimeMillis()
        for (c in cands) if (temp[c]?.let { it > now } == true) return Verdict.PASS
        for (c in cands) if (c in feed) return Verdict(true, Reason["feed"])
        if (settings.current.premiumRules) {
            for (c in cands) if (PrefixRules.isPremium(c)) return Verdict(true, Reason["premium"])
        }
        return Verdict.PASS
    }

    // ---- mutations (each persists then refreshes the in-memory copy) ----

    suspend fun addUserBlock(number: String, note: String) {
        val n = NumberNormalizer.clean(number)
        if (n.isEmpty()) return
        if (NumberNormalizer.isEmergency(n)) return
        db.userBlockDao().upsert(UserBlock(n, note, System.currentTimeMillis()))
        user = db.userBlockDao().all().flatMap { indexForms(it.number) }.toHashSet()
    }

    suspend fun removeUserBlock(number: String) {
        val n = NumberNormalizer.clean(number)
        db.userBlockDao().delete(n)
        user = db.userBlockDao().all().flatMap { indexForms(it.number) }.toHashSet()
    }

    suspend fun tempAllow(number: String, durationMs: Long) {
        val n = NumberNormalizer.clean(number)
        if (n.isEmpty()) return
        val expires = System.currentTimeMillis() + durationMs
        db.tempAllowDao().upsert(TempAllow(n, expires))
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
        feed = activeFeedNumbers(db.spamDao().all())
    }
}
