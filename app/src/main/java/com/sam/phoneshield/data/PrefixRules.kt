package com.sam.phoneshield.data

/**
 * Deliberate prefix rules — the only wildcard-style blocking in the app.
 *
 * South Africa premium-rate (toll) services, per the ICASA Numbering Plan:
 *  - 087 NDC (all of 0870-0879): premium-rate services
 *  - 091 and 092 NDCs: released 2016 specifically as additional premium-rate
 *    numbers "in support of transparency and to protect consumers from
 *    undue harm" (ICASA Numbering Plan Regulations, 2016, explanatory document)
 *
 * Calls to premium-rate numbers cost the caller; nobody legitimate is
 * calling you from one, so the rule blocks all of them. Users can disable
 * it in settings.
 */
object PrefixRules {

    val SA_PREMIUM_PREFIXES: List<String> = (0..9).flatMap { x ->
        listOf("2787$x", "2791$x", "2792$x", "087$x", "091$x", "092$x")
    }

    fun isPremium(digits: String): Boolean = SA_PREMIUM_PREFIXES.any { digits.startsWith(it) }
}
