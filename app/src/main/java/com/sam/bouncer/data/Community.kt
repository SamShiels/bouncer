package com.sam.bouncer.data

import com.sam.bouncer.data.sources.FeedFetcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody

/**
 * Community reporting: one small POST per reported call, opt-in.
 *
 * What leaves the device (only when the user has enabled community
 * reporting): the number, the app's random device UUID (minted on first
 * launch; not ANDROID_ID, never an account identifier), and a client
 * version string. The server salt-hashes the number, stores it without a
 * link to the token, dedups per device and rate-limits per IP — the app
 * sends exactly what the public web form sends.
 */
object Community {
    /** Client string sent with every report: app id + version name. */
    const val CLIENT = "bouncer/0.2.0"

    fun reportUrl(baseUrl: String): String = baseUrl.trimEnd('/') + "/report"

    /**
     * Posts one report. True on 200 (duplicate of an earlier report from
     * this device — still a valid report) or 202 (new); false on any other
     * outcome. The caller decides what to tell the user.
     */
    suspend fun report(fetch: FeedFetcher, baseUrl: String, number: String, token: String): Boolean =
        withContext(Dispatchers.IO) {
            val digits = NumberNormalizer.clean(number)
            if (digits.isEmpty()) return@withContext false
            val body = """{"number":"$digits","token":"$token","client":"$CLIENT"}"""
                .toRequestBody("application/json".toMediaType())
            val r = fetch(reportUrl(baseUrl), "POST", body, emptyMap())
            r.ok
        }
}
