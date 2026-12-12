package com.sam.bouncer

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationChannelGroup
import android.app.NotificationManager
import android.os.Build
import android.telephony.TelephonyManager
import android.util.Log
import androidx.room.Room
import com.sam.bouncer.call.Notifier
import com.sam.bouncer.data.CallLog
import com.sam.bouncer.data.Meta
import com.sam.bouncer.data.NumberNormalizer
import com.sam.bouncer.data.BouncerDatabase
import com.sam.bouncer.data.FeedManager
import com.sam.bouncer.data.SettingsRepo
import com.sam.bouncer.data.SpamEntry
import com.sam.bouncer.data.SpamStore
import com.sam.bouncer.data.SpamStore.Verdict
import com.sam.bouncer.data.SyncWorker
import com.sam.bouncer.data.sources.CallShieldSource
import com.sam.bouncer.data.sources.FeedFetcher
import com.sam.bouncer.data.sources.HttpFeedFetcher
import com.sam.bouncer.data.sources.SeedLoader
import com.sam.bouncer.data.sources.SnapshotSource
import com.sam.bouncer.data.sources.SpamSource
import com.sam.bouncer.data.sources.UrlSource
import com.sam.bouncer.ui.RoleState
import com.squareup.moshi.Moshi
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import java.util.UUID
import java.util.concurrent.TimeUnit

class BouncerApp : Application() {

    lateinit var db: BouncerDatabase
        private set
    lateinit var settings: SettingsRepo
        private set
    lateinit var store: SpamStore
        private set
    lateinit var fetch: FeedFetcher
        private set
    val roles: RoleState by lazy { RoleState(this).also { it.refresh() } }
    val http: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(120, TimeUnit.SECONDS)
            .followRedirects(true)
            .build()
    }
    val moshi: Moshi = Moshi.Builder().add(KotlinJsonAdapterFactory()).build()
    /**
     * App-lifetime background scope. The exception handler turns any
     * failure in the maintenance work below (seed load, settings,
     * migration, WorkManager init — the latter is a known source of OEM
     * crashes) into a log line instead of a cold-start process death.
     */
    val scope = CoroutineScope(
        SupervisorJob() + Dispatchers.Main + CoroutineExceptionHandler { _, e ->
            Log.e(TAG, "background work failed", e)
        },
    )

    /**
     * Country for number normalization (the screening callback carries no
     * country): the user's explicit choice (Colophon / block dialog) wins;
     * otherwise SIM country, then the UI locale.
     */
    fun deviceCountry(): String? {
        val override = settings.current.country
            .trim().uppercase()
            .takeIf { it.isNotEmpty() && it.length == 2 }
        if (override != null) return override
        val tm = getSystemService(TELEPHONY_SERVICE) as? TelephonyManager
        val sim = tm?.simCountryIso?.uppercase()?.takeIf { it.isNotBlank() && it.length == 2 }
        if (sim != null) return sim
        return resources.configuration.locales.get(0).country
            ?.uppercase()?.takeIf { it.isNotBlank() && it.length == 2 }
    }

    override fun onCreate() {
        super.onCreate()
        instance = this

        createNotificationChannels()

        db = Room.databaseBuilder(this, BouncerDatabase::class.java, DB_NAME)
            .addMigrations(BouncerDatabase.MIGRATION_1_2)
            .fallbackToDestructiveMigration()
            .build()
        settings = SettingsRepo(db, moshi)
        store = SpamStore(db, settings, scope)
        fetch = HttpFeedFetcher(http)

        scope.launch {
            // First thing: start the block-list load as early as possible.
            // A call can arrive within a second of this process starting
            // (the screen services cold-start us), and the screening
            // callback runs on the main thread — the load must already be
            // in flight, and must never block or throw on the main thread.
            store.preload()
            deviceToken() // first launch: mint the report identity eagerly
            settings.load()
            loadSeedIfFirstRun()
            purgeLegacySaRows()
            store.migrateNumberForms(deviceCountry())
            store.rebuild()
            SyncWorker.schedulePeriodic(this@BouncerApp)
            // First run: fetch fresh data right away if a network is available.
            if (settings.current.autoSync) SyncWorker.syncNow(this@BouncerApp)
        }
    }

    fun markOnboarded() {
        scope.launch {
            settings.update { it.copy(onboarded = true) }
            SyncWorker.schedulePeriodic(this@BouncerApp)
            syncNow()
        }
    }

    /**
     * First install: load the bundled CallShield seed so the block list
     * works offline from the very first call.
     */
    private suspend fun loadSeedIfFirstRun() {
        if (db.metaDao().get(BouncerDatabase.META_SEED_LOADED) != null) return
        val text = assets.open("spam_seed.json").bufferedReader().use { it.readText() }
        val seed = SeedLoader().parse(text)
        if (db.spamDao().countByOrigin(SpamEntry.ORIGIN_CALLSHIELD) == 0) {
            db.spamDao().insertAll(seed.entries)
        }
        db.metaDao().upsert(Meta(BouncerDatabase.META_SEED_LOADED, seed.version ?: "seed"))
        seed.version?.let {
            db.metaDao().upsert(Meta(BouncerDatabase.sourceVersionKey(SpamEntry.ORIGIN_CALLSHIELD), it))
        }
    }

    /**
     * One-time purge of the pre-community bundled South African list
     * (origin "sa"): the asset and its build-time generator were removed —
     * the data now lives in the community report server's signed snapshot,
     * which the sync workers fetch live. Idempotent: fresh installs have
     * no such rows. (Literal, not a constant: ORIGIN_SA is gone.)
     */
    private suspend fun purgeLegacySaRows() {
        db.spamDao().deleteByOrigin("sa")
        db.metaDao().delete(BouncerDatabase.sourceVersionKey("sa"))
    }

    /**
     * Identity for community spam reports: a random UUID the app minted for
     * itself on first launch. It deliberately reads no device identifiers
     * (no IMEI, no MAC, no ANDROID_ID) — it is a random token, and it
     * rotates only when app data is wiped. The report server stores just a
     * salted hash of it, for rate limiting; it identifies a device, never
     * a person.
     */
    suspend fun deviceToken(): String {
        metaString(BouncerDatabase.META_DEVICE_UUID)?.let { return it }
        val fresh = UUID.randomUUID().toString()
        setMeta(BouncerDatabase.META_DEVICE_UUID, fresh)
        return fresh
    }

    fun activeSources(): List<SpamSource> {
        val s = settings.current
        val list = mutableListOf<SpamSource>()
        if (s.callShieldEnabled) list += CallShieldSource(fetch)
        for (f in s.feeds) {
            if (f.enabled && f.url.isNotBlank()) list += UrlSource(f.id, f.url.trim(), fetch, f.name)
        }
        // The signed community snapshot syncs only when the user opted in;
        // its rows label calls ("suspected spam") and never block.
        if (s.communityEnabled && s.communityUrl.isNotBlank()) {
            list += SnapshotSource(fetch, s.communityUrl.trim())
        }
        return list
    }

    /** Feed management backing the Feeds screen (testable in isolation). */
    val feeds: FeedManager by lazy { FeedManager(db, settings, store, ::syncNow) }

    suspend fun metaString(key: String): String? = db.metaDao().get(key)?.value

    suspend fun setMeta(key: String, value: String) {
        db.metaDao().upsert(Meta(key, value))
    }

    suspend fun clearMeta(key: String) {
        db.metaDao().delete(key)
    }

    // WorkManager entry points, both routed through the guarded app
    // scope: WorkManager initialization is a known source of OEM crashes
    // (restricted or null system services on background-killed apps), and
    // it must never run unguarded on the main thread — not from a button
    // click, not from androidx.startup's eager ContentProvider (removed
    // from the merged manifest for the same reason; see
    // AndroidManifest.xml).

    /** Re-arm the recurring feed-sync (periodic, Wi-Fi-only). */
    fun schedulePeriodic() {
        scope.launch { SyncWorker.schedulePeriodic(this@BouncerApp) }
    }

    /** Queue an immediate sync (Wi-Fi-only, exponential backoff). */
    fun syncNow() {
        scope.launch { SyncWorker.syncNow(this@BouncerApp) }
    }

    /**
     * Log a call the app made a verdict on — every received call, passed or
     * blocked — and (when it was blocked) post the blocked-call notification.
     * Received calls log with direction "in"; [com.sam.bouncer.call.RedirectService]
     * logs voicemail forwards as "out".
     */
    fun recordCall(number: String, verdict: Verdict, notify: Boolean, direction: String = "in") {
        // A private call arrives with no digits: keep the placeholder instead
        // of dropping the row.
        val digits = NumberNormalizer.clean(number).ifEmpty { number.trim() }
        if (digits.isEmpty()) return
        // Blocked rows carry the block reason; rang rows carry "" or the
        // "Suspected spam (…)" label (a label never blocks, so a rang row
        // can still carry a reason).
        val reason = verdict.reason.orEmpty()
        scope.launch(Dispatchers.IO) {
            db.callLogDao().insert(
                CallLog(number = digits, ts = System.currentTimeMillis(), reason = reason,
                    blocked = verdict.blocked, direction = direction)
            )
        }
        if (notify) Notifier.notifyBlocked(this, digits, reason)
    }

    private fun createNotificationChannels() {
        val mgr = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= 28) {
            mgr.createNotificationChannelGroup(NotificationChannelGroup(GROUP, "Bouncer"))
        }
        val channel = NotificationChannel(CH_BLOCK, "Blocked calls", NotificationManager.IMPORTANCE_DEFAULT)
        channel.group = GROUP
        channel.description = "A call was blocked or silenced by Bouncer"
        mgr.createNotificationChannel(channel)
        val warn = NotificationChannel(CH_WARN, "Spam warnings", NotificationManager.IMPORTANCE_DEFAULT)
        warn.group = GROUP
        warn.description = "An incoming call matched the community list (warn mode)"
        mgr.createNotificationChannel(warn)
    }

    companion object {
        const val TAG = "Bouncer"
        const val DB_NAME = "bouncer.db"
        const val GROUP = "bouncer"
        const val CH_BLOCK = "blocked"
        const val CH_WARN = "warn"

        @Volatile
        var instance: BouncerApp? = null
            private set

        fun get(): BouncerApp =
            instance ?: throw IllegalStateException("BouncerApp not created")
    }
}
