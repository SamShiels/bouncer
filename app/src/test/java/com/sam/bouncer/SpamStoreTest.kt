package com.sam.bouncer

import com.sam.bouncer.data.AppSettings
import com.sam.bouncer.data.BlockedCall
import com.sam.bouncer.data.BlockedCallDao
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
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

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

open class FakeBlockedCallDao : BlockedCallDao {
    val calls = mutableListOf<BlockedCall>()
    override suspend fun recent(limit: Int) = calls.sortedByDescending { it.ts }.take(limit)
    override suspend fun insert(call: BlockedCall) {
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
    val blockedCallDao = FakeBlockedCallDao()
    val tempAllowDao = FakeTempAllowDao()
    val metaDao = FakeMetaDao()

    override fun spamDao() = spamDao
    override fun userBlockDao() = userBlockDao
    override fun blockedCallDao() = blockedCallDao
    override fun tempAllowDao() = tempAllowDao
    override fun metaDao() = metaDao
    override fun clearAllTables() {}

    override fun createInvalidationTracker() = InvalidationTracker(this)

    protected override fun createOpenHelper(config: DatabaseConfiguration): SupportSQLiteOpenHelper =
        throw UnsupportedOperationException("fake database")
}

// ---------- tests ----------

class SpamStoreTest {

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
        val store = SpamStore(db, settings)
        if (!premiumRules) runBlocking { settings.update { it.copy(premiumRules = false) } }
        runBlocking { store.rebuild() }
        return Triple(store, settings, db)
    }

    @Test
    fun `unknown number passes`() {
        val (store, _, _) = fixture(feed = listOf(SpamEntry("15551234567")))
        val v = store.verdict("tel:27999888777", "ZA")
        assertFalse(v.blocked)
    }

    @Test
    fun `feed match blocks with feed reason`() {
        val (store, _, _) = fixture(feed = listOf(SpamEntry("15551234567", "robocall", 42)))
        val v = store.verdict("tel:+15551234567", "US")
        assertTrue(v.blocked)
        assertEquals("Known spam number", v.reason)
    }

    @Test
    fun `SA local form of a feed number blocks`() {
        val (store, _, _) = fixture(feed = listOf(SpamEntry("27111234567")))
        val v = store.verdict("0111234567", "ZA")
        assertTrue(v.blocked)
        assertEquals("Known spam number", v.reason)
    }

    @Test
    fun `feed row stored in local form blocks international dialing`() {
        val (store, _, _) = fixture(feed = listOf(SpamEntry("0111234567")))
        val v = store.verdict("+27111234567", "ZA")
        assertTrue(v.blocked)
        assertEquals("Known spam number", v.reason)
    }

    @Test
    fun `emergency floor beats feed`() {
        // 10111 is SA police; even if a feed contained it, it must pass.
        val (store, _, _) = fixture(feed = listOf(SpamEntry("10111")))
        assertFalse(store.verdict("tel:10111", "ZA").blocked)
        assertFalse(store.verdict("tel:112", "ZA").blocked)
        assertFalse(store.verdict("tel:911", "US").blocked)
    }

    @Test
    fun `user block beats everything`() {
        val (store, _, _) = fixture(
            feed = listOf(SpamEntry("27821234567")),
            user = listOf(UserBlock("27821234567")),
        )
        val v = store.verdict("+27821234567", "ZA")
        assertTrue(v.blocked)
        assertEquals("Your block list", v.reason)
    }

    @Test
    fun `temporary allow beats feed and premium`() {
        val (store, _, db) = fixture(
            feed = listOf(SpamEntry("27821234567")),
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
        val (store, _, _) = fixture(feed = listOf(SpamEntry("27111234567")))
        runBlocking { store.tempAllow("0111234567", 24 * 3600 * 1000L) }
        assertFalse(store.verdict("+27111234567", "ZA").blocked)
    }

    @Test
    fun `feedSynced replaces only its own origin`() {
        val (store, _, db) = fixture(feed = listOf(SpamEntry("15551234567", "spam", 1, SpamEntry.ORIGIN_CALLSHIELD)))
        db.spamDao.entries += SpamEntry("27119999999", "spam", 1, SpamEntry.ORIGIN_SA)
        runBlocking {
            store.feedSynced(SpamEntry.ORIGIN_SA, listOf(SpamEntry("27118888888")))
        }
        // SA snapshot replaced (new number only), callshield untouched
        assertFalse(db.spamDao.entries.any { it.number == "27119999999" && it.origin == SpamEntry.ORIGIN_SA })
        assertTrue(db.spamDao.entries.any { it.number == "27118888888" && it.origin == SpamEntry.ORIGIN_SA })
        assertTrue(db.spamDao.entries.any { it.number == "15551234567" && it.origin == SpamEntry.ORIGIN_CALLSHIELD })
        // in-memory store reflects the swap
        assertTrue(store.verdict("tel:+27118888888", "ZA").blocked)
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
                    """{"blockAction":"reject","silentForward":false,"voicemail":"","premiumRules":true,"autoSync":true,"syncHours":6,"wifiOnly":true,"callShieldEnabled":true,"saEnabled":true,"feeds":[],"onboarded":false,"customUrl":"","customEnabled":false}""",
                ),
            )
        }
        val settings = SettingsRepo(db, moshi)
        runBlocking { settings.load() }
        assertEquals("", settings.current.country)
        assertEquals(AppSettings.ACTION_REJECT, settings.current.blockAction)
    }
}
