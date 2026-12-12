package com.sam.bouncer.call

import android.Manifest
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.util.Log
import android.widget.Toast
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.sam.bouncer.BouncerApp
import com.sam.bouncer.R
import com.sam.bouncer.data.NumberNormalizer
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.launch

/**
 * One notification per blocked/silenced call, with "Permit 24 h" and
 * "Block permanently" actions — plus a "Report" action when community
 * reporting is enabled, which sends the number to the community server.
 */
object Notifier {
    private const val TAG = "Notifier"

    private val id = AtomicInteger(1)

    const val ACTION_PERMIT = "com.sam.bouncer.PERMIT"
    const val ACTION_BLOCK = "com.sam.bouncer.BLOCK"
    const val ACTION_REPORT = "com.sam.bouncer.REPORT"
    const val ACTION_OPEN = "com.sam.bouncer.OPEN"
    const val EXTRA_NUMBER = "number"

    fun notifyBlocked(ctx: Context, digits: String, reason: String) {
        // This method runs on the main thread in the middle of call
        // screening. Android 13+ apps without POST_NOTIFICATIONS get their
        // notification silently dropped by the framework (some OEM ROMs
        // throw instead), so check the permission ourselves: skip with a
        // log line, and never let an exception reach the call path.
        if (!notificationsAllowed(ctx)) {
            Log.w(TAG, "POST_NOTIFICATIONS not granted; blocked-call notification skipped")
            return
        }
        val app = BouncerApp.get()
        val nmgr = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as android.app.NotificationManager
        val display = NumberNormalizer.displayExpanded(digits, app.deviceCountry())

        val builder = NotificationCompat.Builder(ctx, BouncerApp.CH_BLOCK)
            .setSmallIcon(R.drawable.ic_shield)
            .setContentTitle("Blocked: $display")
            .setContentText(reason)
            .setStyle(NotificationCompat.BigTextStyle().bigText(reason))
            .setAutoCancel(true)
            .setContentIntent(actionIntent(ctx, ACTION_OPEN, digits))
            .addAction(0, "Permit 24 h", actionIntent(ctx, ACTION_PERMIT, digits))
            .addAction(0, "Block permanently", actionIntent(ctx, ACTION_BLOCK, digits))
        val s = app.settings.current
        if (s.communityEnabled && s.communityUrl.isNotBlank()) {
            builder.addAction(0, "Report", actionIntent(ctx, ACTION_REPORT, digits))
        }
        nmgr.notify(id.getAndIncrement(), builder.build())
    }

    fun cancelAll(ctx: Context) {
        (ctx.getSystemService(Context.NOTIFICATION_SERVICE) as android.app.NotificationManager).cancelAll()
    }

    /**
     * May this app post notifications right now? The permission does not
     * exist below Android 13; on 13+ the user can deny it at runtime, in
     * which case posting is pointless (framework drops it) and, on some
     * OEM ROMs, actively dangerous.
     */
    private fun notificationsAllowed(ctx: Context): Boolean =
        Build.VERSION.SDK_INT < 33 ||
            ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) ==
                PackageManager.PERMISSION_GRANTED

    private fun actionIntent(ctx: Context, action: String, digits: String): PendingIntent {
        val intent = Intent(ctx, BlockActionReceiver::class.java).apply {
            this.action = action
            putExtra(EXTRA_NUMBER, digits)
        }
        return PendingIntent.getBroadcast(
            ctx,
            (action + digits).hashCode(),
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }
}

/**
 * Handles notification actions:
 *  - PERMIT:  24 h temporary allow (false-positive escape hatch)
 *  - BLOCK:   move the number into the user block list
 *  - REPORT:  send the number to the community report server (opt-in)
 *  - OPEN:    bring the app to the front
 */
class BlockActionReceiver : BroadcastReceiver() {

    override fun onReceive(ctx: Context, intent: Intent) {
        val app = BouncerApp.get()
        val digits = intent.getStringExtra(Notifier.EXTRA_NUMBER) ?: return

        when (intent.action) {
            Notifier.ACTION_PERMIT ->
                app.scope.launch { app.store.tempAllow(digits, 24 * 3600 * 1000L, app.deviceCountry()) }
            Notifier.ACTION_BLOCK ->
                app.scope.launch { app.store.addUserBlock(digits, "Blocked from call notification", app.deviceCountry()) }
            Notifier.ACTION_REPORT ->
                app.scope.launch {
                    val url = app.settings.current.communityUrl.trim()
                    val ok = url.isNotBlank() &&
                        try {
                            com.sam.bouncer.data.Community.report(app.fetch, url, digits, app.deviceToken())
                        } catch (e: Exception) {
                            false
                        }
                    Toast.makeText(
                        ctx,
                        if (ok) "Reported to the community" else "Report didn't go through — try again later",
                        Toast.LENGTH_SHORT,
                    ).show()
                }
            Notifier.ACTION_OPEN ->
                ctx.startActivity(
                    Intent(ctx, com.sam.bouncer.ui.MainActivity::class.java)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
                )
        }
        Notifier.cancelAll(ctx)
    }
}
