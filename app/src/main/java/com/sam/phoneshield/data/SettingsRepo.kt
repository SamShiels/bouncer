package com.sam.phoneshield.data

import com.squareup.moshi.Moshi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** All user-facing configuration, stored as one JSON blob in the meta table. */
data class AppSettings(
    val blockAction: String = ACTION_REJECT, // ACTION_REJECT | ACTION_SILENCE
    val silentForward: Boolean = false,
    val voicemail: String = "",
    val premiumRules: Boolean = true,
    val autoSync: Boolean = true,
    val syncHours: Int = 6,
    val wifiOnly: Boolean = true,
    val callShieldEnabled: Boolean = true,
    val customUrl: String = "",
    val customEnabled: Boolean = false,
    val onboarded: Boolean = false,
) {
    companion object {
        const val ACTION_REJECT = "reject"
        const val ACTION_SILENCE = "silence"
    }
}

class SettingsRepo(
    private val db: PhoneShieldDatabase,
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
        val meta = db.metaDao().get(PhoneShieldDatabase.META_SETTINGS)
        var next = meta?.let { jsonAdapter.fromJson(it.value) } ?: AppSettings()
        // Pre-rename DBs stored the old "label" action; fall back to reject.
        if (next.blockAction !in setOf(AppSettings.ACTION_REJECT, AppSettings.ACTION_SILENCE)) {
            next = next.copy(blockAction = AppSettings.ACTION_REJECT)
        }
        _state.value = next
        _loaded.value = true
    }

    suspend fun update(transform: (AppSettings) -> AppSettings) {
        val next = transform(_state.value)
        _state.value = next
        db.metaDao().upsert(Meta(PhoneShieldDatabase.META_SETTINGS, jsonAdapter.toJson(next)))
    }
}
