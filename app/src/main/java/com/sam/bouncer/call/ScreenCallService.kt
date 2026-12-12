package com.sam.bouncer.call

import android.os.Build
import android.os.SystemClock
import android.telecom.Call
import android.telecom.CallScreeningService
import android.util.Log
import com.sam.bouncer.BouncerApp
import com.sam.bouncer.data.AppSettings
import com.sam.bouncer.data.NumberNormalizer

/**
 * Call screening (Android 11+, role granted at onboarding).
 *
 * For every incoming call the system hands us [Call.Details] (handle,
 * presentation, remote-party name) and expects a [CallResponse] within a
 * few seconds. We look the number up in the store and respond with the
 * configured action:
 *
 *  - reject:  the call is cut off; a notification with "Permit 24 h" /
 *             "Block permanently" is posted
 *  - silence: the call connects without ringing; the user sees the
 *             notification and answers or hangs up
 *
 * A community-matched number in "warn" mode (the default) is a third
 * state: the call rings normally, but [WarningService] floats a card
 * over the dialer with the report count while it rings.
 *
 * Pass, emergency and user-allowed numbers get an empty response — the
 * call rings normally.
 *
 * Every call — blocked, silenced, rang, or unknown (no handle) — is
 * written to the call log, so the Ledger shows everything the phone
 * received.
 *
 * Cold start: this callback runs on the main thread, and the OS may have
 * killed the process (screen lock, low memory — common on MIUI) so that
 * this call is what restarts it. The block-list load is then still in
 * flight, and a database read on this thread is a crash, not a delay.
 * So: wait a bounded amount (in small slices, main thread stays
 * responsive) for the load; if it lands in time the first call after a
 * kill is fully protected, and if it doesn't, this one call rings — the
 * process never dies, and every call after the load lands is protected.
 *
 * The "process never dies" part is enforced, not just a convention: the
 * whole callback body is wrapped so that any failure — a ROM's
 * notification manager, a telephony edge case, the database — is logged
 * and fails open (the call rings) instead of killing a process that may
 * have been restarted by this very call.
 */
class ScreenCallService : CallScreeningService() {

    override fun onScreenCall(details: Call.Details) {
        // Whether we have sent a response for this call yet. If something
        // throws before that, the catch sends an empty one (the call
        // rings); if it throws after, the verdict already stands.
        var responded = false
        try {
            val app = BouncerApp.get()
            val number = details.handle?.toString() ?: NumberNormalizer.UNKNOWN

            if (!app.store.isLoaded) {
                app.store.preload()
                val deadline = SystemClock.elapsedRealtime() + COLD_LOAD_WAIT_MS
                while (!app.store.isLoaded && SystemClock.elapsedRealtime() < deadline) {
                    SystemClock.sleep(16)
                }
                if (!app.store.isLoaded) {
                    Log.w(TAG, "store not loaded within ${COLD_LOAD_WAIT_MS} ms; $number will ring")
                }
            }

            val verdict = app.store.verdict(number, app.deviceCountry())
            val builder = CallResponse.Builder()

            if (!verdict.blocked) {
                // A null handle can match no rule, so it never blocks. As
                // before we skip respondToCall for those (the system times
                // out and the call rings); the call is still logged as
                // "unknown".
                if (details.handle != null) {
                    respondToCall(details, builder.build())
                    responded = true
                }
                app.recordCall(number, verdict, notify = false)
                // Warn tier: the call rings, but the number is in the
                // community snapshot — float the report-count card over
                // the dialer (no-op unless the overlay permission is
                // granted; the notification is the fallback).
                verdict.communityCount?.let { n -> WarningService.show(app, number, n) }
                return
            }

            when (app.settings.current.blockAction) {
                AppSettings.ACTION_SILENCE -> builder.setSilenceCall(true)
                else -> builder.setRejectCall(true)
            }
            // Since API 31, setRejectCall/setSilenceCall no longer imply a
            // disallowed call — the response must be marked disallowed or
            // build() throws IllegalStateException and crashes the process.
            // On API 30 the old builder set the allowed flag implicitly.
            if (Build.VERSION.SDK_INT >= 31) builder.setDisallowCall(true)
            respondToCall(details, builder.build())
            responded = true

            app.recordCall(number, verdict, notify = true)
            Log.i(TAG, "blocked $number (${verdict.reason})")
        } catch (e: Exception) {
            // The process must never die mid-screening: on a locked phone
            // this callback may be what restarts a process the OEM just
            // killed, and anything in the chain — the ROM's notification
            // manager, telephony, the database — can throw. Fail open:
            // the call rings, the app lives, and every later call is
            // screened normally.
            Log.e(TAG, "screening failed; failing open", e)
            if (!responded) {
                try {
                    respondToCall(details, CallResponse.Builder().build())
                } catch (e2: Exception) {
                    Log.e(TAG, "fail-open response also failed", e2)
                }
            }
        }
    }

    companion object {
        private const val TAG = "ScreenCall"

        /**
         * How long a cold process may hold the main thread for the
         * block-list load before letting the call ring. Well under the
         * system's screening window, and the wait is in 16 ms slices, so
         * this can neither ANR nor miss the response deadline by much.
         */
        private const val COLD_LOAD_WAIT_MS = 1000L
    }
}
