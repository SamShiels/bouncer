package com.sam.bouncer.call

import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.PixelFormat
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.Settings
import android.util.Log
import android.view.Gravity
import android.view.WindowManager
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ComposeView
import androidx.core.app.NotificationCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.savedstate.SavedStateRegistry
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import com.sam.bouncer.BouncerApp
import com.sam.bouncer.R
import com.sam.bouncer.data.NumberNormalizer
import com.sam.bouncer.ui.community.WarningCard
import com.sam.bouncer.ui.theme.BouncerTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * The "warn" tier of community screening: the call is neither rejected
 * nor silenced, and while it is ringing a card floats over the dialer
 * showing the number and the community report count, so the user decides.
 *
 * It is a foreground service for the life of the ring so an OEM process
 * kill cannot drop the overlay mid-call; the notification is also the
 * fallback when the "display over other apps" permission is not granted
 * — the card cannot then be drawn, but the warning still reaches the
 * user (and on a locked phone it is the only thing visible anyway).
 *
 * The window is not touch-modal and transparent everywhere but the card,
 * so touches pass through to the dialer and the user can still answer or
 * reject the call the normal way. The card's own buttons — block (into
 * the personal block list), permit (24 h), dismiss — end the warning; if
 * nothing is tapped it goes away after [AUTO_DISMISS_MS], about the
 * length of a ring-to-voicemail window.
 */
class WarningService : Service() {

    private var wm: WindowManager? = null
    private var card: ComposeView? = null
    private var owner: CardOwners? = null
    private val timer = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    override fun onCreate() {
        super.onCreate()
        wm = getSystemService(WINDOW_SERVICE) as WindowManager
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val app = BouncerApp.get()
        val number = intent?.getStringExtra(EXTRA_NUMBER)
        val count = intent?.getIntExtra(EXTRA_COUNT, 0) ?: 0
        if (number.isNullOrBlank()) {
            stopAll()
            return START_NOT_STICKY
        }
        try {
            val display = NumberNormalizer.displayExpanded(NumberNormalizer.clean(number), app.deviceCountry())
            val n = NotificationCompat.Builder(this, BouncerApp.CH_WARN)
                .setSmallIcon(R.drawable.ic_shield)
                .setContentTitle("Incoming call · $display")
                .setContentText("Suspected spam — reported $count times by the community")
                .setCategory(NotificationCompat.CATEGORY_CALL)
                .setOngoing(true)
                .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
                .build()
            if (Build.VERSION.SDK_INT >= 29) {
                // shortService (3-minute cap) fits the ring-to-voicemail
                // window. The phoneCall type is off-limits here: it needs
                // MANAGE_OWN_CALLS (signature) or the DIALER role, which a
                // call-screening app does not hold.
                startForeground(NF_WARNING, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SHORT_SERVICE)
            } else {
                startForeground(NF_WARNING, n)
            }
        } catch (e: Exception) {
            // A ROM that denies the foreground start: log and skip the
            // warning. The call itself already rang.
            Log.e(TAG, "foreground start failed; warning skipped", e)
            stopSelf()
            return START_NOT_STICKY
        }
        showCard(app, number, count)
        timer.removeCallbacks(autoDismiss)
        timer.postDelayed(autoDismiss, AUTO_DISMISS_MS)
        return START_NOT_STICKY
    }

    private val autoDismiss = Runnable { stopAll() }

    private fun showCard(app: BouncerApp, number: String, count: Int) {
        val w = wm ?: return
        if (!Settings.canDrawOverlays(this)) {
            Log.w(TAG, "overlay permission not granted; warning is notification-only")
            return
        }
        dismissCard()
        val display = NumberNormalizer.displayExpanded(NumberNormalizer.clean(number), app.deviceCountry())
        // An overlay window has no Activity, so nothing sets the ViewTree
        // owners ComposeView requires; hand it one that lives exactly as
        // long as the card.
        val owner = CardOwners()
        owner.resume()
        this.owner = owner
        val card = ComposeView(this)
        // The owner setters are Kotlin-internal in the lifecycle/savedstate
        // libraries; the Java shim reaches them (see OverlayOwners).
        OverlayOwners.attach(card, owner, owner)
        // The card sits in the middle of the screen: the dialer's
        // sticky-immersive confirmation window covers the top of the
        // display while it is up and eats every touch there, so a
        // top-anchored card would be untappable for seconds at a time.
        card.setContent {
            BouncerTheme {
                Box(
                    Modifier.fillMaxSize(),
                    contentAlignment = Alignment.Center,
                ) {
                    WarningCard(
                        display = display,
                        count = count,
                        onBlock = {
                            Log.i(TAG, "card action: block $display")
                            scope.launch {
                                app.store.addUserBlock(number, "From warning card", app.deviceCountry())
                                stopAll()
                            }
                        },
                        onPermit = {
                            Log.i(TAG, "card action: permit 24 h $display")
                            scope.launch {
                                app.store.tempAllow(number, 24 * 3600 * 1000L, app.deviceCountry())
                                stopAll()
                            }
                        },
                        onDismiss = {
                            Log.i(TAG, "card action: dismiss $display")
                            stopAll()
                        },
                    )
                }
            }
        }
        this.card = card
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED,
            PixelFormat.TRANSLUCENT,
        ).apply { gravity = Gravity.TOP or Gravity.START }
        runCatching { w.addView(card, params) }
            .onSuccess { Log.i(TAG, "warning card shown over dialer ($display)") }
            .onFailure { Log.e(TAG, "overlay addView failed; warning is notification-only", it) }
    }

    private fun dismissCard() {
        card?.let { c ->
            runCatching {
                owner?.destroy()
                wm?.removeView(c)
            }
        }
        card = null
    }

    /**
     * The ComposeView's ViewTree owners: a one-shot lifecycle
     * (CREATED→RESUMED when the card shows, destroyed when it goes) and a
     * saved-state registry. A plain Service holds no LifecycleOwner of its
     * own, and an overlay window receives none from the framework.
     */
    private class CardOwners : LifecycleOwner, SavedStateRegistryOwner {
        private val registry = LifecycleRegistry(this)
        private val controller = SavedStateRegistryController.create(this)

        init { controller.performRestore(null) }

        override val lifecycle: Lifecycle get() = registry
        override val savedStateRegistry: SavedStateRegistry get() = controller.savedStateRegistry

        fun resume() {
            if (lifecycle.currentState < Lifecycle.State.RESUMED) {
                registry.handleLifecycleEvent(Lifecycle.Event.ON_CREATE)
                registry.handleLifecycleEvent(Lifecycle.Event.ON_START)
                registry.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
            }
        }

        fun destroy() {
            if (lifecycle.currentState != Lifecycle.State.DESTROYED) {
                registry.handleLifecycleEvent(Lifecycle.Event.ON_PAUSE)
                registry.handleLifecycleEvent(Lifecycle.Event.ON_STOP)
                registry.handleLifecycleEvent(Lifecycle.Event.ON_DESTROY)
            }
        }
    }

    private fun stopAll() {
        timer.removeCallbacks(autoDismiss)
        dismissCard()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        scope.cancel()
        dismissCard()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        private const val TAG = "Warning"
        const val EXTRA_NUMBER = "number"
        const val EXTRA_COUNT = "count"
        const val NF_WARNING = 9001

        /** About the length of a ring-to-voicemail window. */
        private const val AUTO_DISMISS_MS = 60_000L

        /**
         * Float the warning for a ringing, community-matched call. Called
         * from the screening callback, which runs inside Telecom's binding
         * and is therefore exempt from the background foreground-service
         * restriction. Every failure is swallowed: a warning must never
         * take the call path down.
         */
        fun show(app: BouncerApp, number: String, count: Int) {
            val intent = Intent(app, WarningService::class.java).apply {
                putExtra(EXTRA_NUMBER, number)
                putExtra(EXTRA_COUNT, count)
            }
            runCatching { app.startForegroundService(intent) }
                .onFailure { Log.e(TAG, "warning service start failed; call rings, no card", it) }
        }
    }
}
