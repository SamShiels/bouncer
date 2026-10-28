package com.sam.phoneshield

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationChannelGroup
import android.app.NotificationManager
import android.os.Build
import android.telephony.TelephonyManager
import androidx.room.Room
import com.sam.phoneshield.call.Notifier
import com.sam.phoneshield.data.BlockedCall
import com.sam.phoneshield.data.Meta
import com.sam.phoneshield.data.NumberNormalizer
import com.sam.phoneshield.data.PhoneShieldDatabase
import com.sam.phoneshield.data.SettingsRepo
import com.sam.phoneshield.data.SpamStore
import com.sam.phoneshield.data.SyncWorker
import com.sam.phoneshield.data.sources.CallShieldSource
import com.sam.phoneshield.data.sources.FeedFetcher
import com.sam.phoneshield.data.sources.HttpFeedFetcher
import com.sam.phoneshield.data.sources.SeedLoader
import com.sam.phoneshield.data.sources.SpamSource
import com.sam.phoneshield.data.sources.UrlSource
import com.sam.phoneshield.ui.RoleState
import com.squareup.moshi.Moshi
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

class PhoneShieldApp : Application() {

    lateinit var db: PhoneShieldDatabase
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
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    /**
     * Best-effort device country for number normalization (the screening
     * callback carries no country): SIM country first, then the UI locale.
     */
    fun deviceCountry(): String? {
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

        db = Room.databaseBuilder(this, PhoneShieldDatabase::class.java, DB_NAME)
            .fallbackToDestructiveMigration()
            .build()
        settings = SettingsRepo(db, moshi)
        store = SpamStore(db, settings)
        fetch = HttpFeedFetcher(http)

        scope.launch {
            settings.load()
            loadSeedIfFirstRun()
            store.rebuild()
            SyncWorker.schedulePeriodic(this@PhoneShieldApp)
            // First run: fetch fresh data right away if a network is available.
            if (settings.current.autoSync) SyncWorker.syncNow(this@PhoneShieldApp)
        }
    }

    fun markOnboarded() {
        scope.launch {
            settings.update { it.copy(onboarded = true) }
            SyncWorker.schedulePeriodic(this@PhoneShieldApp)
            syncNow()
        }
    }

    /** First install: load the bundled seed so the block list works offline. */
    private suspend fun loadSeedIfFirstRun() {
        if (db.metaDao().get(PhoneShieldDatabase.META_SEED_LOADED) != null) return
        val text = assets.open("spam_seed.json").bufferedReader().use { it.readText() }
        val seed = SeedLoader().parse(text)
        if (db.spamDao().countByOrigin("callshield") == 0) {
            db.spamDao().insertAll(seed.entries)
        }
        db.metaDao().upsert(Meta(PhoneShieldDatabase.META_SEED_LOADED, seed.version ?: "seed"))
        seed.version?.let {
            db.metaDao().upsert(Meta(PhoneShieldDatabase.sourceVersionKey("callshield"), it))
        }
    }

    fun activeSources(): List<SpamSource> {
        val s = settings.current
        val list = mutableListOf<SpamSource>()
        if (s.callShieldEnabled) list += CallShieldSource(fetch)
        if (s.customEnabled && s.customUrl.isNotBlank()) list += UrlSource("custom", s.customUrl.trim(), fetch)
        return list
    }

    suspend fun metaString(key: String): String? = db.metaDao().get(key)?.value

    suspend fun setMeta(key: String, value: String) {
        db.metaDao().upsert(Meta(key, value))
    }

    fun schedulePeriodic() = SyncWorker.schedulePeriodic(this)

    fun syncNow() = SyncWorker.syncNow(this)

    /** Log a blocked/silenced call and (for rejections) notify. */
    fun recordBlocked(number: String, reason: String, notify: Boolean) {
        val digits = NumberNormalizer.clean(number)
        if (digits.isEmpty()) return
        scope.launch(Dispatchers.IO) {
            db.blockedCallDao().insert(BlockedCall(number = digits, ts = System.currentTimeMillis(), reason = reason))
        }
        if (notify) Notifier.notifyBlocked(this, digits, reason)
    }

    private fun createNotificationChannels() {
        val mgr = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= 28) {
            mgr.createNotificationChannelGroup(NotificationChannelGroup(GROUP, "Phone Shield"))
        }
        val channel = NotificationChannel(CH_BLOCK, "Blocked calls", NotificationManager.IMPORTANCE_DEFAULT)
        channel.group = GROUP
        channel.description = "A call was blocked or silenced by Phone Shield"
        mgr.createNotificationChannel(channel)
    }

    companion object {
        const val DB_NAME = "phoneshield.db"
        const val GROUP = "phoneshield"
        const val CH_BLOCK = "blocked"

        @Volatile
        var instance: PhoneShieldApp? = null
            private set

        fun get(): PhoneShieldApp =
            instance ?: throw IllegalStateException("PhoneShieldApp not created")
    }
}
