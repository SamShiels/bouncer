package com.sam.phoneshield.call

import android.os.Build
import android.telecom.Call
import android.telecom.CallScreeningService
import android.util.Log
import com.sam.phoneshield.PhoneShieldApp
import com.sam.phoneshield.data.AppSettings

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
 * Pass, emergency and user-allowed numbers get an empty response — the
 * call rings normally.
 */
class ScreenCallService : CallScreeningService() {

    override fun onScreenCall(details: Call.Details) {
        val app = PhoneShieldApp.get()
        val number = details.handle?.toString() ?: return

        val verdict = app.store.verdict(number, app.deviceCountry())
        val builder = CallResponse.Builder()

        if (!verdict.blocked) {
            respondToCall(details, builder.build())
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

        app.recordBlocked(number, verdict.reason ?: "spam", notify = true)
        Log.i(TAG, "blocked $number (${verdict.reason})")
    }

    companion object {
        private const val TAG = "ScreenCall"
    }
}
