package com.sam.bouncer

import com.sam.bouncer.data.AppSettings
import com.sam.bouncer.data.FeedConfig
import com.sam.bouncer.data.CallLog
import com.sam.bouncer.data.CallLogDao
import com.sam.bouncer.data.Meta
import com.sam.bouncer.data.MetaDao
import com.sam.bouncer.data.BouncerDatabase
import com.sam.bouncer.data.SettingsRepo
import com.sam.bouncer.data.SpamDao
import com.sam.bouncer.data.SpamEntry
import com.sam.bouncer.data.SpamStore
import com.sam.bouncer.data.TempAllow
import com.sam.bouncer.data.TempAllowDao
import com.squareup.moshi.Moshi
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import com.sam.bouncer.data.UserBlock
import com.sam.bouncer.data.UserBlockDao
import androidx.room.DatabaseConfiguration
import androidx.room.InvalidationTracker
import androidx.sqlite.db.SupportSQLiteOpenHelper
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Collections

// ---------- fakes ----------

open class FakeSpamDao : SpamDao {
    val entries = mutableListOf<SpamEntry>()
    override suspend fun all() = entries.toList()
    override fun allSync() = entries.toList()
    override suspend fun byOrigin(origin: String) = entries.filter { it.origin == origin }
    override suspend fun countByOrigin(origin: String) = entries.count { it.origin == origin }
    override suspend fun deleteByOrigin(origin: String) {
        entries.removeAll { it.origin == origin }
    }

    override suspend fun insertAll(e: List<SpamEntry>) {
        entries += e
    }
}

open class FakeUserBlockDao : UserBlockDao {
    val blocks = mutableMapOf<String, UserBlock>()
    override suspend fun all() = blocks.values.sortedByDescending { it.addedAt }
    override fun allSync() = blocks.values.sortedByDescending { it.addedAt }
    override suspend fun byNumber(number: String) = blocks[number]
    override suspend fun upsert(block: UserBlock) {
        blocks[block.number] = block
    }

    override suspend fun delete(number: String) {
        blocks.remove(number)
    }
}

open class FakeCallLogDao : CallLogDao {
    val calls = mutableListOf<CallLog>()
    override suspend fun recent(limit: Int) = calls.sortedByDescending { it.ts }.take(limit)
    override suspend fun insert(call: CallLog) {
        calls.add(call)
    }

    override suspend fun clear() {
        calls.clear()
    }
}

open class FakeTempAllowDao : TempAllowDao {
    val allows = mutableMapOf<String, TempAllow>()
    override suspend fun all() = allows.values.toList()
    override fun allSync() = allows.values.toList()
    override suspend fun upsert(allow: TempAllow) {
        allows[allow.number] = allow
    }

    override suspend fun delete(number: String) {
        allows.remove(number)
    }

    override suspend fun purge(now: Long) {
        allows.entries.removeIf { it.value.expiresAt < now }
    }
}

open class FakeMetaDao : MetaDao {
    val meta = mutableMapOf<String, Meta>()
    override suspend fun get(key: String) = meta[key]
    override suspend fun upsert(m: Meta) {
        meta[m.key] = m
    }

    override suspend fun delete(key: String) {
        meta.remove(key)
    }
}

class FakeDb : BouncerDatabase() {
    val spamDao = FakeSpamDao()
    val userBlockDao = FakeUserBlockDao()
    val callLogDao = FakeCallLogDao()
    val tempAllowDao = FakeTempAllowDao()
    val metaDao = FakeMetaDao()

    override fun spamDao() = spamDao
    override fun userBlockDao() = userBlockDao
    override fun callLogDao() = callLogDao
    override fun tempAllowDao() = tempAllowDao
    override fun metaDao() = metaDao
    override fun clearAllTables() {}

    override fun createInvalidationTracker() = InvalidationTracker(this)

    protected override fun createOpenHelper(config: DatabaseConfiguration): SupportSQLiteOpenHelper =
        throw UnsupportedOperationException("fake database")
}

// ---------- tests ----------

class SpamStoreTest {
    /** Feed id the fixture registers so feed rows are "active" origins. */
    private val TEST_FEED = "my-feed"

    private fun scope() = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private fun fixture(
        feed: List<SpamEntry> = emptyList(),
        user: List<UserBlock> = emptyList(),
        premiumRules: Boolean = true,
    ): Triple<SpamStore, SettingsRepo, FakeDb> {
        val db = FakeDb()
        db.spamDao.entries += feed
        user.forEach { db.userBlockDao.blocks[it.number] = it }
        val moshi = Moshi.Builder().add(KotlinJsonAdapterFactory()).build()
        val settings = SettingsRepo(db, moshi)
        val store = SpamStore(db, settings, scope())
        runBlocking {
            settings.update {
                it.copy(
                    premiumRules = premiumRules,
                    feeds = listOf(FeedConfig(TEST_FEED, "Test feed", "https://x.example/l.txt")),
                )
            }
        }
        runBlocking { store.rebuild() }
        return Triple(store, settings, db)
    }

    @Test
    fun `unknown number passes`() {
        val (store, _, _) = fixture(feed = listOf(SpamEntry("15551234567", "spam", 1, TEST_FEED)))
        val v = store.verdict("tel:27999888777", "ZA")
        assertFalse(v.blocked)
    }

    @Test
    fun `feed match blocks with feed reason`() {
        val (store, _, _) = fixture(feed = listOf(SpamEntry("15551234567", "robocall", 42, TEST_FEED)))
        val v = store.verdict("tel:+15551234567", "US")
        assertTrue(v.blocked)
        assertEquals("Known spam number", v.reason)
    }

    @Test
    fun `SA local form of a feed number blocks`() {
        val (store, _, _) = fixture(feed = listOf(SpamEntry("27111234567", "spam", 1, TEST_FEED)))
        val v = store.verdict("0111234567", "ZA")
        assertTrue(v.blocked)
        assertEquals("Known spam number", v.reason)
    }

    @Test
    fun `feed row stored in local form blocks international dialing`() {
        val (store, _, _) = fixture(feed = listOf(SpamEntry("0111234567", "spam", 1, TEST_FEED)))
        val v = store.verdict("+27111234567", "ZA")
        assertTrue(v.blocked)
        assertEquals("Known spam number", v.reason)
    }

    @Test
    fun `emergency floor beats feed`() {
        // 10111 is SA police; even if a feed contained it, it must pass.
        val (store, _, _) = fixture(feed = listOf(SpamEntry("10111", "spam", 1, TEST_FEED)))
        assertFalse(store.verdict("tel:10111", "ZA").blocked)
        assertFalse(store.verdict("tel:112", "ZA").blocked)
        assertFalse(store.verdict("tel:911", "US").blocked)
    }

    @Test
    fun `user block beats everything`() {
        val (store, _, _) = fixture(
            feed = listOf(SpamEntry("27821234567", "spam", 1, TEST_FEED)),
            user = listOf(UserBlock("27821234567")),
        )
        val v = store.verdict("+27821234567", "ZA")
        assertTrue(v.blocked)
        assertEquals("Your block list", v.reason)
    }

    @Test
    fun `temporary allow beats feed and premium`() {
        val (store, _, db) = fixture(
            feed = listOf(SpamEntry("27821234567", "spam", 1, TEST_FEED)),
            premiumRules = true,
        )
        runBlocking { store.tempAllow("27821234567", 24 * 3600 * 1000L) }
        assertFalse(store.verdict("+27821234567", "ZA").blocked)
        // expired allow no longer applies
        runBlocking { db.tempAllowDao.purge(System.currentTimeMillis() + 25 * 3600 * 1000L) }
        runBlocking { store.rebuild() }
        assertTrue(store.verdict("+27821234567", "ZA").blocked)
    }

    @Test
    fun `user block beats temporary allow`() {
        val (store, _, db) = fixture(user = listOf(UserBlock("27821234567")))
        runBlocking { store.tempAllow("27821234567", 24 * 3600 * 1000L) }
        assertTrue(store.verdict("+27821234567", "ZA").blocked)
        db.tempAllowDao.allSync() // touch to keep fake consistent
    }

    @Test
    fun `premium rule blocks 087 range when enabled`() {
        val (store, _, _) = fixture()
        val v = store.verdict("tel:0870123456", "ZA")
        assertTrue(v.blocked)
        assertEquals("Premium-rate number", v.reason)
    }

    @Test
    fun `premium rule blocks 091 and 092`() {
        val (store, _, _) = fixture()
        assertTrue(store.verdict("tel:091123456", "ZA").blocked)
        assertTrue(store.verdict("tel:0921234567", "ZA").blocked)
    }

    @Test
    fun `premium rule disabled lets 087 through`() {
        val (store, _, _) = fixture(premiumRules = false)
        assertFalse(store.verdict("tel:0870123456", "ZA").blocked)
    }

    @Test
    fun `ordinary SA numbers are not premium`() {
        val (store, _, _) = fixture()
        assertFalse(store.verdict("tel:0111234567", "ZA").blocked)
        assertFalse(store.verdict("tel:0211234567", "ZA").blocked)
        assertFalse(store.verdict("tel:0821234567", "ZA").blocked)
    }

    @Test
    fun `addUserBlock persists and applies immediately`() {
        val (store, _, db) = fixture()
        runBlocking { store.addUserBlock("011 123 4567", "annoying") }
        assertTrue(store.verdict("tel:0111234567", "ZA").blocked)
        assertEquals(1, db.userBlockDao.blocks.size)
    }

    @Test
    fun `addUserBlock refuses emergency numbers`() {
        val (store, _, db) = fixture()
        runBlocking {
            store.addUserBlock("112", "")
            store.addUserBlock("tel:10111", "")
        }
        assertTrue(db.userBlockDao.blocks.isEmpty())
    }

    @Test
    fun `removeUserBlock stops blocking`() {
        val (store, _, db) = fixture(user = listOf(UserBlock("27821234567")))
        runBlocking { store.removeUserBlock("27821234567") }
        assertFalse(store.verdict("+27821234567", "ZA").blocked)
        assertTrue(db.userBlockDao.blocks.isEmpty())
    }

    @Test
    fun `user block stored locally also blocks international dialing`() {
        val (store, _, _) = fixture()
        runBlocking { store.addUserBlock("0111234567", "") }
        assertTrue(store.verdict("+27111234567", "ZA").blocked)
    }

    @Test
    fun `addUserBlock with country stores international form`() {
        val (store, _, db) = fixture()
        runBlocking { store.addUserBlock("07700900123", "", "GB") }
        assertEquals(setOf("447700900123"), db.userBlockDao.blocks.keys)
        assertTrue(store.verdict("+447700900123", "GB").blocked)
        assertTrue(store.verdict("07700900123", "GB").blocked)
    }

    @Test
    fun `addUserBlock plus-prefixed stored as-is despite other country`() {
        val (store, _, db) = fixture()
        runBlocking { store.addUserBlock("+27 11 123 4567", "", "DE") }
        assertEquals(setOf("27111234567"), db.userBlockDao.blocks.keys)
    }

    @Test
    fun `migrateNumberForms rewrites legacy national rows to international`() {
        val (store, _, db) = fixture(user = listOf(UserBlock("0871234567")))
        runBlocking {
            assertEquals(1, store.migrateNumberForms("ZA"))
            assertEquals(setOf("27871234567"), db.userBlockDao.blocks.keys)
            assertTrue(store.verdict("+27871234567", "ZA").blocked)
            assertTrue(store.verdict("0871234567", "ZA").blocked)
        }
    }

    @Test
    fun `migrateNumberForms is idempotent and leaves other rows alone`() {
        val (store, _, db) = fixture(user = listOf(UserBlock("27871234567"), UserBlock("112")))
        runBlocking {
            assertEquals(0, store.migrateNumberForms("ZA"))
            assertEquals(setOf("27871234567", "112"), db.userBlockDao.blocks.keys)
            assertEquals(0, store.migrateNumberForms("ZA"))
        }
    }

    @Test
    fun `migrateNumberForms rewrites legacy temp allows too`() {
        val (store, _, db) = fixture()
        runBlocking {
            db.tempAllowDao.allows += "0111234567" to TempAllow("0111234567", System.currentTimeMillis() + 3600_000)
            assertEquals(1, store.migrateNumberForms("ZA"))
            assertEquals(setOf("27111234567"), db.tempAllowDao.allows.keys)
        }
    }

    @Test
    fun `temp allow stored locally also exempts international dialing`() {
        val (store, _, _) = fixture(feed = listOf(SpamEntry("27111234567", "spam", 1, TEST_FEED)))
        runBlocking { store.tempAllow("0111234567", 24 * 3600 * 1000L) }
        assertFalse(store.verdict("+27111234567", "ZA").blocked)
    }

    @Test
    fun `feedSynced replaces only its own origin`() {
        val (store, settings, db) = fixture()
        db.spamDao.entries += SpamEntry("15551234567", "spam", 1, "other-feed")
        db.spamDao.entries += SpamEntry("27119999999", "spam", 1, "my-feed")
        runBlocking {
            settings.update {
                it.copy(
                    feeds = listOf(
                        FeedConfig("my-feed", "My feed", "https://x.example/l.txt"),
                        FeedConfig("other-feed", "Other feed", "https://y.example/l.txt"),
                    ),
                )
            }
            store.rebuild()
        }
        assertTrue(store.verdict("tel:+27119999999", "ZA").blocked)
        runBlocking {
            store.feedSynced("my-feed", listOf(SpamEntry("27118888888", "spam", 1, TEST_FEED)))
        }
        // The feed's snapshot is replaced (new number only); the other feed untouched
        assertFalse(db.spamDao.entries.any { it.number == "27119999999" && it.origin == "my-feed" })
        assertTrue(db.spamDao.entries.any { it.number == "27118888888" && it.origin == "my-feed" })
        assertTrue(db.spamDao.entries.any { it.number == "15551234567" && it.origin == "other-feed" })
        // In-memory store reflects the swap
        assertTrue(store.verdict("tel:+27118888888", "ZA").blocked)
        assertFalse(store.verdict("tel:+27119999999", "ZA").blocked)
        assertTrue(store.verdict("tel:+15551234567", "US").blocked) // other feed untouched
    }

    @Test
    fun `settings round-trip through meta`() {
        val (_, settings, db) = fixture()
        runBlocking {
            settings.update { it.copy(premiumRules = false, syncHours = 24) }
        }
        val saved = db.metaDao.meta[BouncerDatabase.META_SETTINGS]
        assertTrue(saved != null)
        val fresh = SettingsRepo(db, Moshi.Builder().add(KotlinJsonAdapterFactory()).build())
        runBlocking { fresh.load() }
        assertFalse(fresh.current.premiumRules)
        assertEquals(24, fresh.current.syncHours)
    }

    @Test
    fun `settings json without country key loads with default`() {
        // Pre-country-feature saves have no "country" key; the adapter must
        // fall back to the default instead of failing.
        val db = FakeDb()
        val moshi = Moshi.Builder().add(KotlinJsonAdapterFactory()).build()
        runBlocking {
            db.metaDao.upsert(
                Meta(
                    BouncerDatabase.META_SETTINGS,
                    """{"blockAction":"reject","silentForward":false,"voicemail":"","premiumRules":true,"autoSync":true,"syncHours":6,"wifiOnly":true,"saEnabled":true,"feeds":[],"onboarded":false,"customUrl":"","customEnabled":false}""",
                ),
            )
        }
        val settings = SettingsRepo(db, moshi)
        runBlocking { settings.load() }
        assertEquals("", settings.current.country)
        assertEquals(AppSettings.ACTION_REJECT, settings.current.blockAction)
    }

    // ---------- cold start: the main-thread crash regression ----------
    //
    // On phones where the OS kills the process (screen lock, low memory —
    // common on MIUI), the next incoming call cold-starts the app and the
    // screening callback calls verdict() on the MAIN thread. The old
    // ensureLoaded() then ran a synchronous Room query on the main thread
    // → IllegalStateException → process death ("keeps stopping" dialog)
    // and a missed call. Invariants pinned below:
    //   - verdict() on an unloaded store never touches the DAOs and
    //     degrades to "let it ring";
    //   - preload() loads in the background; the next verdict is real;
    //   - a failed load leaves verdicts open and never throws.

    /** Fake DB that records every synchronous DAO query with its calling thread. */
    private class ColdDb : BouncerDatabase() {
        val syncAccess = Collections.synchronizedList(mutableListOf<Pair<String, Thread>>())
        var failSync = false

        fun record(name: String) {
            syncAccess += name to Thread.currentThread()
            if (failSync) throw IllegalStateException("synchronous DAO query: $name")
        }

        inner class RSpamDao : SpamDao {
            val entries = mutableListOf<SpamEntry>()
            override suspend fun all() = entries.toList()
            override fun allSync(): List<SpamEntry> { record("SpamDao.allSync"); return entries.toList() }
            override suspend fun byOrigin(origin: String) = entries.filter { it.origin == origin }
            override suspend fun countByOrigin(origin: String) = entries.count { it.origin == origin }
            override suspend fun deleteByOrigin(origin: String) { entries.removeAll { it.origin == origin } }
            override suspend fun insertAll(e: List<SpamEntry>) { entries += e }
        }

        inner class RUserBlockDao : UserBlockDao {
            val blocks = mutableMapOf<String, UserBlock>()
            override suspend fun all() = blocks.values.toList()
            override fun allSync(): List<UserBlock> { record("UserBlockDao.allSync"); return blocks.values.toList() }
            override suspend fun byNumber(number: String) = blocks[number]
            override suspend fun upsert(block: UserBlock) { blocks[block.number] = block }
            override suspend fun delete(number: String) { blocks.remove(number) }
        }

        inner class RTempAllowDao : TempAllowDao {
            val allows = mutableMapOf<String, TempAllow>()
            override suspend fun all() = allows.values.toList()
            override fun allSync(): List<TempAllow> { record("TempAllowDao.allSync"); return allows.values.toList() }
            override suspend fun upsert(allow: TempAllow) { allows[allow.number] = allow }
            override suspend fun delete(number: String) { allows.remove(number) }
            override suspend fun purge(now: Long) { allows.entries.removeIf { it.value.expiresAt < now } }
        }

        val spamDao = RSpamDao()
        val userBlockDao = RUserBlockDao()
        val tempAllowDao = RTempAllowDao()
        val callLogDao = FakeCallLogDao()
        val metaDao = FakeMetaDao()

        override fun spamDao() = spamDao
        override fun userBlockDao() = userBlockDao
        override fun callLogDao() = callLogDao
        override fun tempAllowDao() = tempAllowDao
        override fun metaDao() = metaDao
        override fun clearAllTables() {}
        override fun createInvalidationTracker() = InvalidationTracker(this)
        protected override fun createOpenHelper(config: DatabaseConfiguration): SupportSQLiteOpenHelper =
            throw UnsupportedOperationException("fake database")
    }

    private fun moshi() = Moshi.Builder().add(KotlinJsonAdapterFactory()).build()

    @Test
    fun `cold verdict passes without any synchronous database access`() {
        val db = ColdDb()
        val store = SpamStore(db, SettingsRepo(db, moshi()), scope())
        assertFalse(store.isLoaded)

        // A number that WOULD be blocked once the store is loaded (premium
        // range, rules enabled by default).
        val v = store.verdict("tel:0871234567", "ZA")

        assertFalse(v.blocked) // degrades to "let it ring" — no throw
        // The crash invariant: the synchronous DAO queries (the ones Room
        // forbids on the main thread) never ran on the calling thread.
        val onCaller = db.syncAccess.filter { it.second == Thread.currentThread() }
        assertTrue("synchronous DAO access on the caller's thread: $onCaller", onCaller.isEmpty())
    }

    @Test
    fun `preload loads in the background and the next verdict is real`() {
        val db = ColdDb()
        db.spamDao.entries += SpamEntry("27111234567", "spam", 1, TEST_FEED)
        val settings = SettingsRepo(db, moshi())
        runBlocking {
            settings.update { it.copy(feeds = listOf(FeedConfig(TEST_FEED, "Test feed", "https://x.example/l.txt"))) }
        }
        val store = SpamStore(db, settings, scope())
        assertFalse(store.verdict("tel:0871234567", "ZA").blocked) // cold: rings

        store.preload()
        val deadline = System.currentTimeMillis() + 5000
        while (!store.isLoaded && System.currentTimeMillis() < deadline) Thread.sleep(10)
        assertTrue("preload did not land", store.isLoaded)

        assertTrue(store.verdict("tel:0871234567", "ZA").blocked)
        assertEquals("Premium-rate number", store.verdict("tel:0871234567", "ZA").reason)
        assertTrue(store.verdict("tel:+27111234567", "ZA").blocked) // feed row now matches
        // The load read the database — but only off the caller's thread.
        assertTrue(db.syncAccess.isNotEmpty())
        assertTrue(db.syncAccess.all { it.second != Thread.currentThread() })
    }

    @Test
    fun `a failing preload leaves verdicts open instead of throwing`() {
        val db = ColdDb()
        db.failSync = true
        val store = SpamStore(db, SettingsRepo(db, moshi()), scope())
        store.preload()

        val deadline = System.currentTimeMillis() + 5000
        while (db.syncAccess.isEmpty() && System.currentTimeMillis() < deadline) Thread.sleep(10)
        assertTrue("preload never attempted the read", db.syncAccess.isNotEmpty())

        assertFalse(store.isLoaded) // the load failed; the store stays cold
        assertFalse(store.verdict("tel:0871234567", "ZA").blocked) // open, no exception
    }

    // ---- community actions: warn / block above / block all ----

    private fun communityFixture(
        reports: Int,
        action: String,
        blockThreshold: Int = 10,
        labelThreshold: Int = 3,
        enabled: Boolean = true,
    ): Triple<SpamStore, SettingsRepo, FakeDb> {
        val (store, settings, db) = fixture(
            feed = listOf(SpamEntry("27829876543", reports = reports, origin = SpamEntry.ORIGIN_COMMUNITY)),
        )
        runBlocking {
            settings.update {
                it.copy(
                    communityEnabled = enabled,
                    communityAction = action,
                    communityBlockThreshold = blockThreshold,
                    communityThreshold = labelThreshold,
                )
            }
            store.rebuild()
        }
        return Triple(store, settings, db)
    }

    @Test
    fun `warn mode never blocks but labels and reports the count`() {
        val (store, _, _) = communityFixture(reports = 99, action = AppSettings.COMMUNITY_ACTION_WARN)
        val v = store.verdict("tel:+27829876543", "ZA")
        assertFalse(v.blocked)
        assertEquals("Suspected spam (99 community reports)", v.reason)
        assertEquals(99, v.communityCount)
    }

    @Test
    fun `warn mode below the label threshold rings without a label but keeps the count`() {
        val (store, _, _) = communityFixture(reports = 1, action = AppSettings.COMMUNITY_ACTION_WARN)
        val v = store.verdict("tel:+27829876543", "ZA")
        assertFalse(v.blocked)
        assertNull(v.reason)
        assertEquals(1, v.communityCount)
    }

    @Test
    fun `block above blocks past the threshold with a distinct reason`() {
        val (store, _, _) = communityFixture(reports = 11, action = AppSettings.COMMUNITY_ACTION_BLOCK_ABOVE)
        val v = store.verdict("tel:+27829876543", "ZA")
        assertTrue(v.blocked)
        assertEquals("Community block (11 community reports)", v.reason)
        assertEquals(11, v.communityCount)
    }

    @Test
    fun `block above at exactly the threshold only labels`() {
        val (store, _, _) = communityFixture(reports = 10, action = AppSettings.COMMUNITY_ACTION_BLOCK_ABOVE)
        val v = store.verdict("tel:+27829876543", "ZA")
        assertFalse(v.blocked)
        assertEquals("Suspected spam (10 community reports)", v.reason)
    }

    @Test
    fun `block all blocks a single report`() {
        val (store, _, _) = communityFixture(reports = 1, action = AppSettings.COMMUNITY_ACTION_BLOCK_ALL)
        val v = store.verdict("tel:+27829876543", "ZA")
        assertTrue(v.blocked)
        assertEquals("Community block (1 community report)", v.reason)
    }

    @Test
    fun `the user block list wins over a community block`() {
        val (store, _, db) = communityFixture(reports = 50, action = AppSettings.COMMUNITY_ACTION_BLOCK_ALL)
        db.userBlockDao.blocks["27829876543"] = UserBlock("27829876543")
        runBlocking { store.rebuild() }
        val v = store.verdict("tel:+27829876543", "ZA")
        assertTrue(v.blocked)
        assertEquals("Your block list", v.reason)
    }

    @Test
    fun `a disabled community ignores its snapshot rows`() {
        val (store, _, _) = communityFixture(
            reports = 50,
            action = AppSettings.COMMUNITY_ACTION_BLOCK_ALL,
            enabled = false,
        )
        val v = store.verdict("tel:+27829876543", "ZA")
        assertFalse(v.blocked)
        assertNull(v.reason)
        assertNull(v.communityCount)
    }
}
