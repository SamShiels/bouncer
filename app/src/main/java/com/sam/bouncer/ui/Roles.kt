package com.sam.bouncer.ui

import android.app.role.RoleManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.compose.runtime.mutableStateOf

/**
 * Tracks the two telecom roles the app needs, plus the overlay permission
 * for the warning card, and builds the system request intents.
 *
 *  - Call SCREENING (Android 11+): lets the app reject or silence
 *    incoming calls. Without it, nothing is blocked.
 *  - Call REDIRECTION (Android 7+): lets blocked calls be forwarded
 *    silently to the user's voicemail.
 *  - Display OVER OTHER APPS (optional): lets the "suspected spam"
 *    warning card be drawn over the dialer. Without it the warning is a
 *    notification only.
 */
class RoleState(private val ctx: Context) {
    private val rm: RoleManager = ctx.getSystemService(RoleManager::class.java)

    val screeningAvailable = mutableStateOf(false)
    val screeningHeld = mutableStateOf(false)
    val redirectionHeld = mutableStateOf(false)
    val overlayGranted = mutableStateOf(false)

    fun refresh() {
        redirectionHeld.value = rm.isRoleHeld(RoleManager.ROLE_CALL_REDIRECTION)
        if (Build.VERSION.SDK_INT >= 30) {
            screeningAvailable.value = rm.isRoleAvailable(RoleManager.ROLE_CALL_SCREENING)
            screeningHeld.value = rm.isRoleHeld(RoleManager.ROLE_CALL_SCREENING)
        } else {
            screeningAvailable.value = false
            screeningHeld.value = false
        }
        overlayGranted.value = Settings.canDrawOverlays(ctx)
    }

    val anyProtectionActive: Boolean
        get() = screeningHeld.value || redirectionHeld.value

    /** @return the role-request intent, or null when unavailable. */
    fun requestScreening(): Intent? =
        if (Build.VERSION.SDK_INT >= 30 && screeningAvailable.value) {
            rm.createRequestRoleIntent(RoleManager.ROLE_CALL_SCREENING)
        } else {
            null
        }

    fun requestRedirection(): Intent =
        rm.createRequestRoleIntent(RoleManager.ROLE_CALL_REDIRECTION)

    /** The system "display over other apps" page for this app. */
    fun requestOverlay(): Intent =
        Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:" + ctx.packageName))
}
