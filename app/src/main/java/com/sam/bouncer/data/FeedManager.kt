package com.sam.bouncer.data

/**
 * User-facing management of block lists: add/remove/toggle URL feeds, the
 * CallShield database, and the signed community-report snapshot.
 *
 * Toggle semantics (deliberate): disabling a list stops it blocking
 * immediately but keeps its rows in the DB, so re-enabling is instant and
 * works offline. Removing a user feed purges its rows and its config.
 */
class FeedManager(
    private val db: BouncerDatabase,
    private val settings: SettingsRepo,
    private val store: SpamStore,
    private val onSyncNow: () -> Unit = {},
) {
    /** Adds a user feed and starts a sync for it. Returns an error message, or null. */
    suspend fun addFeed(name: String, url: String): String? {
        val n = name.trim()
        val u = url.trim()
        if (n.isEmpty()) return "Give the feed a name."
        if (!Regex("^https?://\\S+$").matches(u)) return "Enter a full http:// or https:// URL."
        val taken = settings.current.feeds.mapTo(LinkedHashSet()) { it.id }
        val feed = FeedConfig(feedIdFor(n, taken), n, u)
        settings.update { it.copy(feeds = it.feeds + feed) }
        onSyncNow()
        return null
    }

    /** Removes the feed and purges its numbers; the config is gone too. */
    suspend fun removeFeed(id: String) {
        settings.update { it.copy(feeds = it.feeds.filterNot { f -> f.id == id }) }
        db.spamDao().deleteByOrigin(id)
        db.metaDao().delete(BouncerDatabase.sourceVersionKey(id))
        db.metaDao().delete(BouncerDatabase.sourceErrorKey(id))
        store.rebuild()
    }

    /** Enable/disable a user feed (data kept either way; see class docs). */
    suspend fun setFeedEnabled(id: String, enabled: Boolean) {
        settings.update { it.copy(feeds = it.feeds.map { f -> if (f.id == id) f.copy(enabled = enabled) else f }) }
        store.rebuild()
        if (enabled) onSyncNow()
    }

    /** CallShield toggle; off stops blocking on it immediately (data kept). */
    suspend fun setCallShieldEnabled(enabled: Boolean) {
        settings.update { it.copy(callShieldEnabled = enabled) }
        store.rebuild()
        if (enabled) onSyncNow()
    }

    /**
     * Community reporting toggle. Off stops both halves immediately: no
     * more "suspected spam" labels, and the Report action disappears from
     * blocked-call notifications. On triggers a sync so the snapshot is
     * current; the data, if ever fetched, is kept (re-enabling is instant
     * and works offline).
     */
    suspend fun setCommunityEnabled(enabled: Boolean) {
        settings.update { s ->
            // Installs that predate the public server stored a blank URL;
            // opting in with a blank one would silently do nothing, so fill
            // in the default. A URL the user set is never touched.
            val url = if (enabled && s.communityUrl.isBlank()) AppSettings.DEFAULT_COMMUNITY_URL else s.communityUrl
            s.copy(communityEnabled = enabled, communityUrl = url)
        }
        store.rebuild()
        if (enabled) onSyncNow()
    }

    companion object {
        /** Feed id from a name: lowercase alphanumerics/dashes, unique among [taken]. */
        fun feedIdFor(name: String, taken: Set<String>): String {
            val base = name.lowercase().replace(Regex("[^a-z0-9]+"), "-").trim('-').ifEmpty { "feed" }
            if (base !in taken) return base
            var i = 2
            while ("$base-$i" in taken) i++
            return "$base-$i"
        }
    }
}
