package com.sam.bouncer.data

import com.squareup.moshi.Moshi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * A user-managed feed: a URL serving a text list (one number per line) or a
 * JSON array of numbers. [id] is a unique slug that doubles as the
 * `spam_entry.origin` of the numbers fetched from it.
 */
data class FeedConfig(
    val id: String,
    val name: String,
    val url: String,
    val enabled: Boolean = true,
)

/** All user-facing configuration, stored as one JSON blob in the meta table. */
data class AppSettings(
    val blockAction: String = ACTION_REJECT, // ACTION_REJECT | ACTION_SILENCE
    /**
     * ISO country code used to match local numbers against their
     * international form ("082…" ↔ "2782…"). Empty = auto-detect from the
     * SIM / phone language.
     */
    val country: String = "",
    val silentForward: Boolean = false,
    val voicemail: String = "",
    val premiumRules: Boolean = true,
    val autoSync: Boolean = true,
    val syncHours: Int = 6,
    val wifiOnly: Boolean = true,
    val callShieldEnabled: Boolean = true,
    /**
     * Community reports: opt-in, default OFF. When on, the app fetches the
     * community server's signed snapshot; what a matching call then does is
     * [communityAction].
     */
    val communityEnabled: Boolean = false,
    /** Base URL of the community report server. Default: the public Bouncer DB. */
    val communityUrl: String = DEFAULT_COMMUNITY_URL,
    /**
     * What a call to a community-reported number does: warn (default — the
     * call rings, a card with the report count floats over the dialer, the
     * Ledger row is labelled), blockAbove, or blockAll.
     */
    val communityAction: String = COMMUNITY_ACTION_WARN,
    /** Report count above which a call is blocked in blockAbove mode. */
    val communityBlockThreshold: Int = 10,
    /** Community report count at which a call gets the "suspected spam" label. */
    val communityThreshold: Int = 3,
    /** User-added URL feeds. */
    val feeds: List<FeedConfig> = emptyList(),
    val onboarded: Boolean = false,
    // Legacy single-feed slot (pre-0.2.0); migrated into `feeds` on load.
    val customUrl: String = "",
    val customEnabled: Boolean = false,
) {
    companion object {
        const val ACTION_REJECT = "reject"
        const val ACTION_SILENCE = "silence"
        /** Warn: never blocks; the call rings with the report-count overlay. */
        const val COMMUNITY_ACTION_WARN = "warn"
        /** Block only when the report count is above the block threshold. */
        const val COMMUNITY_ACTION_BLOCK_ABOVE = "blockAbove"
        /** Block every number in the community snapshot. */
        const val COMMUNITY_ACTION_BLOCK_ALL = "blockAll"
        /** Public Bouncer community database (deployed Supabase edge function). */
        const val DEFAULT_COMMUNITY_URL =
            "https://madvwjtlilqrxneoaque.supabase.co/functions/v1/bouncer"
    }
}

class SettingsRepo(
    private val db: BouncerDatabase,
    private val moshi: Moshi,
) {
    private val jsonAdapter = moshi.adapter(AppSettings::class.java)
    private val _state = MutableStateFlow(AppSettings())
    val state: StateFlow<AppSettings> = _state

    /** True once persisted settings have been read (gates the UI). */
    private val _loaded = MutableStateFlow(false)
    val loaded: StateFlow<Boolean> = _loaded

    val current: AppSettings get() = _state.value

    suspend fun load() {
        val meta = db.metaDao().get(BouncerDatabase.META_SETTINGS)
        var next = meta?.let { jsonAdapter.fromJson(it.value) } ?: AppSettings()
        // Pre-rename DBs stored the old "label" action; fall back to reject.
        if (next.blockAction !in setOf(AppSettings.ACTION_REJECT, AppSettings.ACTION_SILENCE)) {
            next = next.copy(blockAction = AppSettings.ACTION_REJECT)
        }
        if (next.communityAction !in setOf(
            AppSettings.COMMUNITY_ACTION_WARN,
            AppSettings.COMMUNITY_ACTION_BLOCK_ABOVE,
            AppSettings.COMMUNITY_ACTION_BLOCK_ALL,
        )) {
            next = next.copy(communityAction = AppSettings.COMMUNITY_ACTION_WARN)
        }
        // One-time migration: the pre-0.2.0 single "custom feed" becomes the
        // first entry of `feeds`; legacy fields are cleared on next save.
        if (next.feeds.isEmpty() && next.customUrl.isNotBlank()) {
            next = next.copy(
                feeds = listOf(
                    FeedConfig(id = "custom", name = "Custom feed", url = next.customUrl.trim(), enabled = next.customEnabled),
                ),
                customUrl = "",
                customEnabled = false,
            )
        }
        _state.value = next
        _loaded.value = true
    }

    suspend fun update(transform: (AppSettings) -> AppSettings) {
        val next = transform(_state.value)
        _state.value = next
        db.metaDao().upsert(Meta(BouncerDatabase.META_SETTINGS, jsonAdapter.toJson(next)))
    }
}
