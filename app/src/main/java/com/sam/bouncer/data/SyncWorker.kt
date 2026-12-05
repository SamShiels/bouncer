package com.sam.bouncer.data

import android.content.Context
import android.util.Log
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.sam.bouncer.BouncerApp
import java.util.concurrent.TimeUnit

/**
 * Syncs every enabled feed. Per feed: a cheap version check first (a 512-byte
 * Range read for CallShield, an If-None-Match GET for the community snapshot,
 * a plain GET for custom feeds); the full snapshot is only fetched when the
 * token changed or is unknown. The feed's table is replaced transactionally;
 * the in-memory store is rebuilt afterwards.
 * A source that fails is logged and skipped — a dead feed must never take
 * down a working one.
 */
class SyncWorker(
    ctx: Context,
    params: WorkerParameters,
) : CoroutineWorker(ctx, params) {

    override suspend fun doWork(): Result {
        val app = applicationContext as BouncerApp
        val sources = app.activeSources()
        var changed = false
        var failures = 0

        for (s in sources) {
            try {
                // Local version first: sources can use it to make the check
                // conditional (the community snapshot sends If-None-Match
                // and costs nothing on a 304).
                val local = app.metaString(BouncerDatabase.sourceVersionKey(s.id))
                val remote = s.latestVersion(local)
                if (remote == null) Log.w(TAG, "${s.id}: no version info from feed; will fetch full snapshot")
                if (remote != null && remote == local) {
                    app.clearMeta(BouncerDatabase.sourceErrorKey(s.id))
                    continue
                }
                val f = s.fetchAllWithVersion()
                app.store.feedSynced(s.id, f.entries)
                app.setMeta(BouncerDatabase.sourceVersionKey(s.id), f.version ?: remote ?: "fetched")
                app.clearMeta(BouncerDatabase.sourceErrorKey(s.id))
                changed = true
            } catch (e: Exception) {
                failures++
                Log.w(TAG, "${s.id}: sync failed: ${e.message}")
                app.setMeta(BouncerDatabase.sourceErrorKey(s.id), e.message ?: e::class.java.simpleName)
            }
        }

        if (changed) app.store.rebuild()
        app.setMeta(BouncerDatabase.META_LAST_SYNC, System.currentTimeMillis().toString())
        app.schedulePeriodic()

        return if (failures == sources.size && sources.isNotEmpty()) {
            Result.retry()
        } else {
            Result.success()
        }
    }

    companion object {
        private const val TAG = "SyncWorker"
        const val WORK_PERIODIC = "bouncer_sync_periodic"
        const val WORK_NOW = "bouncer_sync_now"

        fun schedulePeriodic(app: BouncerApp) {
            val wm = WorkManager.getInstance(app)
            val s = app.settings.current
            if (!s.autoSync) {
                wm.cancelUniqueWork(WORK_PERIODIC)
                return
            }
            val builder = PeriodicWorkRequestBuilder<SyncWorker>(s.syncHours.coerceAtLeast(1).toLong(), TimeUnit.HOURS)
            if (s.wifiOnly) {
                builder.setConstraints(constraints())
            }
            wm.enqueueUniquePeriodicWork(WORK_PERIODIC, ExistingPeriodicWorkPolicy.UPDATE, builder.build())
        }

        fun syncNow(app: BouncerApp) {
            val wm = WorkManager.getInstance(app)
            val builder = OneTimeWorkRequestBuilder<SyncWorker>()
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 1, TimeUnit.MINUTES)
            if (app.settings.current.wifiOnly) {
                builder.setConstraints(constraints())
            }
            wm.enqueueUniqueWork(WORK_NOW, ExistingWorkPolicy.REPLACE, builder.build())
        }

        private fun constraints() = Constraints.Builder()
            .setRequiredNetworkType(NetworkType.UNMETERED)
            .build()
    }
}
