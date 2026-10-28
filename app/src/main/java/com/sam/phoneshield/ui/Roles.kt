package com.sam.phoneshield.ui

import android.app.role.RoleManager
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.compose.runtime.mutableStateOf

/**
 * Tracks the two telecom roles the app needs, and builds the system
 * request-role intents (role framework: android.app.role.RoleManager).
 *
 *  - Call SCREENING (Android 11+): lets the app reject or silence
 *    incoming calls. Without it, nothing is blocked.
 *  - Call REDIRECTION (Android 7+): lets blocked calls be forwarded
 *    silently to the user's voicemail.
 */
class RoleState(ctx: Context) {
    private val rm: RoleManager = ctx.getSystemService(RoleManager::class.java)

    val screeningAvailable = mutableStateOf(false)
    val screeningHeld = mutableStateOf(false)
    val redirectionHeld = mutableStateOf(false)

    fun refresh() {
        redirectionHeld.value = rm.isRoleHeld(RoleManager.ROLE_CALL_REDIRECTION)
        if (Build.VERSION.SDK_INT >= 30) {
            screeningAvailable.value = rm.isRoleAvailable(RoleManager.ROLE_CALL_SCREENING)
            screeningHeld.value = rm.isRoleHeld(RoleManager.ROLE_CALL_SCREENING)
        } else {
            screeningAvailable.value = false
            screeningHeld.value = false
        }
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
}
