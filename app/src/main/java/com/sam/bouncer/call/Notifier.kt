package com.sam.bouncer.call

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import com.sam.bouncer.BouncerApp
import com.sam.bouncer.R
import com.sam.bouncer.data.NumberNormalizer
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.launch

/** One notification per blocked/silenced call, with "Permit 24 h" and "Block" actions. */
object Notifier {
    private val id = AtomicInteger(1)

    const val ACTION_PERMIT = "com.sam.bouncer.PERMIT"
    const val ACTION_BLOCK = "com.sam.bouncer.BLOCK"
    const val ACTION_OPEN = "com.sam.bouncer.OPEN"
    const val EXTRA_NUMBER = "number"

    fun notifyBlocked(ctx: Context, digits: String, reason: String) {
        val nmgr = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as android.app.NotificationManager
        val display = NumberNormalizer.display(digits, BouncerApp.get().deviceCountry())

        val n = NotificationCompat.Builder(ctx, BouncerApp.CH_BLOCK)
            .setSmallIcon(R.drawable.ic_shield)
            .setContentTitle("Blocked: $display")
            .setContentText(reason)
            .setStyle(NotificationCompat.BigTextStyle().bigText(reason))
            .setAutoCancel(true)
            .setContentIntent(actionIntent(ctx, ACTION_OPEN, digits))
            .addAction(0, "Permit 24 h", actionIntent(ctx, ACTION_PERMIT, digits))
            .addAction(0, "Block permanently", actionIntent(ctx, ACTION_BLOCK, digits))
            .build()

        nmgr.notify(id.getAndIncrement(), n)
    }

    fun cancelAll(ctx: Context) {
        (ctx.getSystemService(Context.NOTIFICATION_SERVICE) as android.app.NotificationManager).cancelAll()
    }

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
 *  - PERMIT: 24 h temporary allow (false-positive escape hatch)
 *  - BLOCK:  move the number into the user block list
 *  - OPEN:   bring the app to the front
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
            Notifier.ACTION_OPEN ->
                ctx.startActivity(
                    Intent(ctx, com.sam.bouncer.ui.MainActivity::class.java)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
                )
        }
        Notifier.cancelAll(ctx)
    }
}
