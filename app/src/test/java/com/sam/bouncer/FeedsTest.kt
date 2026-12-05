package com.sam.bouncer

import com.sam.bouncer.data.BouncerDatabase
import com.sam.bouncer.data.FeedConfig
import com.sam.bouncer.data.FeedManager
import com.sam.bouncer.data.Meta
import com.sam.bouncer.data.SettingsRepo
import com.sam.bouncer.data.SpamEntry
import com.sam.bouncer.data.SpamStore
import com.squareup.moshi.Moshi
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Feed management: add/remove/toggle semantics, the legacy custom-feed
 * migration, and the "toggle keeps data, remove purges" contract.
 * Reuses the FakeDb harness from SpamStoreTest (same package).
 */
class FeedsTest {

    private class Fixture {
        val db = FakeDb()
        val settings: SettingsRepo
        val store: SpamStore
        val syncs = mutableListOf<String>()
        val manager: FeedManager

        init {
            val moshi = Moshi.Builder().add(KotlinJsonAdapterFactory()).build()
            settings = SettingsRepo(db, moshi)
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            store = SpamStore(db, settings, scope)
            manager = FeedManager(db, settings, store) { syncs.add("sync") }
            runBlocking {
                settings.load()
                store.rebuild()
            }
        }
    }

    private fun Fixture.seed(origin: String, number: String, reports: Int = 1) {
        runBlocking {
            db.spamDao.entries += SpamEntry(number, "spam", reports, origin)
            store.rebuild()
        }
    }

    // ---------- feedIdFor ----------

    @Test
    fun `feedIdFor slugs names and dedupes`() {
        assertEquals("my-sa-list", FeedManager.feedIdFor("My SA List!", emptySet()))
        assertEquals("my-sa-list", FeedManager.feedIdFor("my sa list", emptySet()))
        assertEquals("my-sa-list-2", FeedManager.feedIdFor("My SA List", setOf("my-sa-list")))
        assertEquals("my-sa-list-3", FeedManager.feedIdFor("My SA List", setOf("my-sa-list", "my-sa-list-2")))
        assertEquals("feed", FeedManager.feedIdFor("!!!", emptySet()))
        assertEquals("feed-2", FeedManager.feedIdFor("!!!", setOf("feed")))
    }

    // ---------- addFeed ----------

    @Test
    fun `addFeed rejects invalid input`() {
        val f = Fixture()
        assertNotNull(runBlocking { f.manager.addFeed("My Feed", "ftp://x.example/l.txt") })
        assertNotNull(runBlocking { f.manager.addFeed("My Feed", "lists.example/l.txt") })
        assertNotNull(runBlocking { f.manager.addFeed("   ", "https://x.example/l.txt") })
        assertTrue(f.settings.current.feeds.isEmpty())
        assertTrue(f.syncs.isEmpty())
    }

    @Test
    fun `addFeed adds the feed and requests a sync`() {
        val f = Fixture()
        val err = runBlocking { f.manager.addFeed("My SA List", "https://lists.example/sa.txt") }
        assertNull(err)
        val feeds = f.settings.current.feeds
        assertEquals(1, feeds.size)
        assertEquals("my-sa-list", feeds[0].id)
        assertEquals("My SA List", feeds[0].name)
        assertEquals("https://lists.example/sa.txt", feeds[0].url)
        assertTrue(feeds[0].enabled)
        assertEquals(listOf("sync"), f.syncs)
    }

    @Test
    fun `addFeed twice with the same name dedupes ids`() {
        val f = Fixture()
        runBlocking {
            assertNull(f.manager.addFeed("My List", "https://a.example/l.txt"))
            assertNull(f.manager.addFeed("My List", "https://b.example/l.txt"))
        }
        assertEquals(listOf("my-list", "my-list-2"), f.settings.current.feeds.map { it.id })
    }

    // ---------- legacy custom-feed migration ----------

    @Test
    fun `legacy customUrl migrates into feeds on load`() {
        val db = FakeDb()
        val moshi = Moshi.Builder().add(KotlinJsonAdapterFactory()).build()
        // A blob as written by 0.1.x: customUrl present, no feeds/saEnabled fields.
        val legacy = """{"blockAction":"reject","callShieldEnabled":true,"customUrl":"https://old.example/list.txt","customEnabled":true}"""
        runBlocking { db.metaDao.upsert(Meta(BouncerDatabase.META_SETTINGS, legacy)) }
        val repo = SettingsRepo(db, moshi)
        runBlocking { repo.load() }
        val s = repo.current
        assertEquals(1, s.feeds.size)
        assertEquals("custom", s.feeds[0].id)
        assertEquals("Custom feed", s.feeds[0].name)
        assertEquals("https://old.example/list.txt", s.feeds[0].url)
        assertTrue(s.feeds[0].enabled)
        assertEquals("", s.customUrl)
    }

    @Test
    fun `migration is skipped when feeds already exist`() {
        val db = FakeDb()
        val moshi = Moshi.Builder().add(KotlinJsonAdapterFactory()).build()
        val blob = """{"feeds":[{"id":"myfeed","name":"My","url":"https://new.example/l.txt","enabled":true}],"customUrl":"https://old.example/list.txt"}"""
        runBlocking { db.metaDao.upsert(Meta(BouncerDatabase.META_SETTINGS, blob)) }
        val repo = SettingsRepo(db, moshi)
        runBlocking { repo.load() }
        val s = repo.current
        assertEquals(1, s.feeds.size)
        assertEquals("myfeed", s.feeds[0].id)
    }

    @Test
    fun `blank legacy customUrl creates no feed`() {
        val db = FakeDb()
        val moshi = Moshi.Builder().add(KotlinJsonAdapterFactory()).build()
        runBlocking {
            db.metaDao.upsert(Meta(BouncerDatabase.META_SETTINGS, """{"customUrl":"  ","customEnabled":false}"""))
        }
        val repo = SettingsRepo(db, moshi)
        runBlocking { repo.load() }
        assertTrue(repo.current.feeds.isEmpty())
    }

    // ---------- toggle semantics ----------

    @Test
    fun `disabling a feed stops blocking but keeps its data`() {
        val f = Fixture()
        f.seed("my-feed", "0821234567")
        runBlocking {
            f.settings.update { it.copy(feeds = listOf(FeedConfig("my-feed", "My feed", "https://x.example/l.txt"))) }
            f.store.rebuild()
        }
        assertTrue(f.store.verdict("tel:0821234567", "ZA").blocked)
        runBlocking { f.manager.setFeedEnabled("my-feed", false) }
        assertFalse(f.store.verdict("tel:0821234567", "ZA").blocked)
        // Data kept in the DB…
        assertEquals(1, runBlocking { f.db.spamDao.countByOrigin("my-feed") })
        // …so re-enabling blocks again with no refetch.
        runBlocking { f.manager.setFeedEnabled("my-feed", true) }
        assertTrue(f.store.verdict("tel:0821234567", "ZA").blocked)
        assertEquals(listOf("sync"), f.syncs) // sync requested on enable only
    }

    @Test
    fun `feed stored in international form blocks an international call`() {
        // Matching is exact on stored digits; candidates() expands local →
        // international (never the reverse), so an international-form call
        // only matches international-form feed entries.
        val f = Fixture()
        runBlocking {
            f.db.spamDao.entries += SpamEntry("27821234567", "spam", 1, "my-feed")
            f.settings.update { it.copy(feeds = listOf(FeedConfig("my-feed", "My feed", "https://x.example/l.txt"))) }
            f.store.rebuild()
        }
        assertTrue(f.store.verdict("+27821234567", "ZA").blocked)
        // the same stored entry also blocks the local form of the call
        assertTrue(f.store.verdict("0821234567", "ZA").blocked)
    }

    @Test
    fun `community toggle stops and restores labels without refetching`() {
        val f = Fixture()
        f.seed(SpamEntry.ORIGIN_COMMUNITY, "0829876543", reports = 5) // ≥ default threshold
        // Off by default: the row exists but labels nothing…
        assertFalse(f.store.verdict("tel:0829876543", "ZA").reason.orEmpty().startsWith("Suspected spam"))
        // …opt in: the label appears with no fetch (data already local).
        runBlocking { f.manager.setCommunityEnabled(true) }
        // Community data labels, never blocks.
        assertFalse(f.store.verdict("tel:0829876543", "ZA").blocked)
        assertTrue(f.store.verdict("tel:0829876543", "ZA").reason.orEmpty().startsWith("Suspected spam"))
        assertEquals(listOf("sync"), f.syncs) // on triggers a sync
        // Toggle off: label stops immediately, no sync.
        runBlocking { f.manager.setCommunityEnabled(false) }
        assertFalse(f.store.verdict("tel:0829876543", "ZA").reason.orEmpty().startsWith("Suspected spam"))
        assertEquals(listOf("sync"), f.syncs)
        // Data kept: re-enabling restores the label with no refetch.
        runBlocking { f.manager.setCommunityEnabled(true) }
        assertTrue(f.store.verdict("tel:0829876543", "ZA").reason.orEmpty().startsWith("Suspected spam"))
    }

    @Test
    fun `disabling callshield stops blocking immediately`() {
        val f = Fixture()
        f.seed(SpamEntry.ORIGIN_CALLSHIELD, "15551234567")
        assertTrue(f.store.verdict("tel:+15551234567", "US").blocked)
        runBlocking { f.manager.setCallShieldEnabled(false) }
        assertFalse(f.store.verdict("tel:+15551234567", "US").blocked)
        runBlocking { f.manager.setCallShieldEnabled(true) }
        assertTrue(f.store.verdict("tel:+15551234567", "US").blocked)
        assertEquals(listOf("sync"), f.syncs) // sync on re-enable only
    }

    @Test
    fun `disabling one feed leaves other origins blocking`() {
        val f = Fixture()
        f.seed("my-feed", "0821234567")
        f.seed("other-feed", "0829876543")
        f.seed(SpamEntry.ORIGIN_CALLSHIELD, "15551234567")
        runBlocking {
            f.settings.update {
                it.copy(feeds = listOf(
                    FeedConfig("my-feed", "My feed", "https://x.example/l.txt"),
                    FeedConfig("other-feed", "Other feed", "https://y.example/l.txt"),
                ))
            }
            f.store.rebuild()
        }
        runBlocking { f.manager.setFeedEnabled("my-feed", false) }
        assertFalse(f.store.verdict("tel:0821234567", "ZA").blocked)
        assertTrue(f.store.verdict("tel:0829876543", "ZA").blocked)
        assertTrue(f.store.verdict("tel:+15551234567", "US").blocked)
    }

    // ---------- removeFeed ----------

    @Test
    fun `removeFeed purges numbers config and version meta`() {
        val f = Fixture()
        val id = "my-feed"
        runBlocking {
            f.db.spamDao.entries += SpamEntry("0821234567", "spam", 1, id)
            f.db.metaDao.upsert(Meta(BouncerDatabase.sourceVersionKey(id), "v1"))
            f.db.metaDao.upsert(Meta(BouncerDatabase.sourceErrorKey(id), "boom"))
            f.settings.update { it.copy(feeds = listOf(FeedConfig(id, "My feed", "https://x.example/l.txt"))) }
            f.store.rebuild()
        }
        assertTrue(f.store.verdict("tel:0821234567", "ZA").blocked)
        runBlocking { f.manager.removeFeed(id) }
        assertFalse(f.store.verdict("tel:0821234567", "ZA").blocked)
        assertEquals(0, runBlocking { f.db.spamDao.countByOrigin(id) })
        assertTrue(f.settings.current.feeds.isEmpty())
        assertNull(f.db.metaDao.meta[BouncerDatabase.sourceVersionKey(id)])
        assertNull(f.db.metaDao.meta[BouncerDatabase.sourceErrorKey(id)])
        assertTrue(f.syncs.isEmpty())
    }
}
