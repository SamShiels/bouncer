package com.sam.bouncer.call

import android.app.Activity
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.SystemClock
import android.util.Log
import android.widget.Toast
import com.sam.bouncer.BouncerApp
import com.sam.bouncer.data.NumberNormalizer

/**
 * Debug-only incoming-call simulator (compiled into debug builds only, see
 * src/debug/AndroidManifest.xml).
 *
 * A physical device cannot be injected with a synthetic call the way the
 * emulator can (`adb emu gsm call` is emulator-console only). This activity
 * runs the exact pipeline [ScreenCallService] runs for a real incoming call:
 *
 *   store.verdict(number) → log → block notification
 *
 * and reports the three things that most often make blocking invisible on a
 * real phone, so "it didn't seem to work" becomes diagnosable:
 *
 *   - CALL_SCREENING role not actually held (or device < Android 11)
 *   - POST_NOTIFICATIONS not granted (rejection happens, the notification
 *     is skipped with a logcat line — the phone just doesn't ring)
 *   - the number simply isn't in any active list (correct behaviour)
 *
 * Usage (debug build, device attached):
 *   adb shell am start -n com.sam.bouncer/.call.CallSimulator --es number 0871234567
 *   adb shell am start -n com.sam.bouncer/.call.CallSimulator --es number +27111234567
 *   adb logcat -s ScreenCall
 *
 * The verdict, log line and notification are real — the notification's
 * "Permit 24 h" / "Block permanently" actions apply real state — but no row
 * is inserted into the call log, so simulated calls never pollute it.
 * Use a number you don't expect to receive calls from.
 */
class CallSimulator : Activity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Debug source set: this class is never compiled into release.
        val number = intent.getStringExtra(EXTRA_NUMBER)
        if (number.isNullOrBlank()) {
            Log.w(TAG, "sim: missing --es number <number>")
            finish()
            return
        }

        val app = BouncerApp.get()
        app.roles.refresh()
        // A cold process (this activity started it) has an empty store;
        // the load is background-only. Wait for it briefly so the
        // simulated verdict is real, not a "not loaded yet" pass.
        app.store.preload()
        val deadline = SystemClock.elapsedRealtime() + 2000
        while (!app.store.isLoaded && SystemClock.elapsedRealtime() < deadline) {
            SystemClock.sleep(16)
        }
        val verdict = app.store.verdict(number, app.deviceCountry())

        val display = NumberNormalizer.display(number, app.deviceCountry())
        val notifications =
            checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) ==
                PackageManager.PERMISSION_GRANTED

        Log.i(
            TAG,
            "sim: $display verdict=${if (verdict.blocked) "BLOCKED (${verdict.reason})" else "pass"} " +
                "screening_role=${app.roles.screeningHeld.value} " +
                "redirection_role=${app.roles.redirectionHeld.value} " +
                "notifications=${if (notifications) "granted" else "DENIED"}",
        )

        if (verdict.blocked) {
            val s = app.settings.current
            if (s.silentForward && s.voicemail.isNotBlank()) {
                Log.i(TAG, "sim: with silent forward on, would forward to ${s.voicemail.trim()}")
            }
            // Same notification the real service posts (recordCall would
            // also insert a log row; we deliberately skip that here).
            Notifier.notifyBlocked(this, NumberNormalizer.clean(number), "Simulated call · ${verdict.reason ?: "spam"}")
            toast("Simulated: $display blocked (${verdict.reason ?: "spam"})")
        } else {
            Log.i(TAG, "sim: $display would ring (not in any active list)")
            toast("Simulated: $display not blocked — would ring")
        }

        finish()
    }

    private fun toast(text: String) {
        Toast.makeText(this, text, Toast.LENGTH_LONG).show()
    }

    companion object {
        const val EXTRA_NUMBER = "number"
        private const val TAG = "ScreenCall"
    }
}
