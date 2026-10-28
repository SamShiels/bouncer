package com.sam.phoneshield.call

import android.net.Uri
import android.telecom.CallRedirectionService
import android.telecom.PhoneAccountHandle
import android.util.Log
import com.sam.phoneshield.PhoneShieldApp

/**
 * Call redirection (Android 7+, role granted at onboarding).
 *
 * When the dialer is about to place a call through the phone account that
 * holds this role, we get a chance to intercept it ([onPlaceCall]). If the
 * number is blocked and "Silent forward" is on, the call is redirected to
 * the user's voicemail; otherwise it is placed as if we were not here.
 *
 * This is the fallback layer on devices without call screening (below
 * Android 11) and the extra teeth on devices that have it: a redirected
 * call never rings the user at all.
 */
class RedirectService : CallRedirectionService() {

    override fun onPlaceCall(callNumber: Uri, account: PhoneAccountHandle, isVideoCall: Boolean) {
        val app = PhoneShieldApp.get()
        val s = app.settings.current

        if (!s.silentForward || s.voicemail.isBlank() || isVideoCall) {
            placeCallUnmodified()
            return
        }

        val verdict = app.store.verdict(callNumber.toString(), app.deviceCountry())
        if (!verdict.blocked) {
            placeCallUnmodified()
            return
        }

        try {
            redirectCall(Uri.parse("tel:" + s.voicemail.trim()), account, false)
            app.recordBlocked(callNumber.toString(), verdict.reason ?: "spam", notify = true)
            Log.i(TAG, "redirected ${callNumber} to voicemail (${verdict.reason})")
        } catch (e: Exception) {
            Log.w(TAG, "redirect failed: ${e.message}")
            placeCallUnmodified()
        }
    }

    /** The system gave up waiting for our decision — ring normally. */
    override fun onRedirectionTimeout() {
        placeCallUnmodified()
    }

    companion object {
        private const val TAG = "Redirect"
    }
}
