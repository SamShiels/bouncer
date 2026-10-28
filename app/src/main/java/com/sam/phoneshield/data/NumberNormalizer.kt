package com.sam.phoneshield.data

/**
 * Converts an incoming call handle into the set of candidate full-digit
 * strings that could match a stored number.
 *
 * Stored numbers are always full international digits without the leading '+'
 * (E.164 minus the sign). Handles arrive in whatever form the network
 * presents them: `tel:+27821234567`, `tel:0821234567`, `tel:821234567`,
 * `tel:0027821234567`, ...
 *
 * Matching is exact on full digits only (no prefix/wildcard matching of feed
 * data) so a partially known number can never block a real person. The one
 * deliberate prefix rule — SA premium-rate ranges — lives in [PrefixRules].
 */
object NumberNormalizer {

    /**
     * Emergency and public-safety numbers. These are the floor: never blocked,
     * never labelled, no matter what any list or rule says.
     * SA: 112 (all networks), 10111 (police), 10128 (fire), 10177 (ambulance),
     * 10133 (police alt), 10122 (police alt); plus common international.
     */
    val EMERGENCY = setOf("112", "911", "999", "10111", "10128", "10177", "10133", "10122")

    private val COUNTRY_CODE = mapOf(
        "ZA" to "27",
        "US" to "1",
        "CA" to "1",
        "GB" to "44",
        "DE" to "49",
        "FR" to "33",
        "IN" to "91",
        "AU" to "61",
        "BR" to "55",
        "NG" to "234",
        "KE" to "254",
        "GH" to "233",
        "TZ" to "255",
        "ZW" to "263",
        "NA" to "264",
        "BW" to "267",
        "MZ" to "258",
    )

    /** Digits only; strips `tel:`/`sip:` schemes, '+', spaces, dashes. */
    fun clean(raw: String?): String {
        if (raw.isNullOrBlank()) return ""
        var s = raw.trim()
        when {
            s.startsWith("tel:") -> s = s.removePrefix("tel:")
            s.startsWith("sip:") -> s = s.removePrefix("sip:")
        }
        return s.filter { it.isDigit() }
    }

    fun isEmergency(handle: String?): Boolean {
        val d = clean(handle)
        if (d.isEmpty()) return false
        if (d in EMERGENCY) return true
        return COUNTRY_CODE.values.any { cc -> d.startsWith(cc) && d.drop(cc.length) in EMERGENCY }
    }

    /**
     * Candidate digit strings for [handle], given the device's SIM [deviceCountry]
     * (ISO country, e.g. "ZA") if known. Always includes the raw digits so an
     * already-international number matches itself.
     */
    fun candidates(handle: String?, deviceCountry: String?): Set<String> {
        val raw = handle?.trim() ?: return emptySet()
        val plus = raw.startsWith("+")
        val d = clean(raw)
        if (d.isEmpty()) return emptySet()

        val out = mutableSetOf<String>()
        if (plus) {
            out.add(d)
            return out
        }

        val cc = deviceCountry?.uppercase()?.takeIf { it.length == 2 }?.let { COUNTRY_CODE[it] }
        if (d.startsWith("00")) {
            val rest = d.removePrefix("00")
            if (rest.isNotEmpty()) out.add(rest)
        }
        when (cc) {
            "27" -> {
                // SA national: 0XX XXX XXXX (10 digits incl. leading 0)
                if (d.length == 10 && d.startsWith("0")) out.add("27" + d.drop(1))
                // SA national without leading 0: XX XXX XXXX (9 digits)
                if (d.length == 9) out.add("27" + d)
                // SA international without '+': 27 XX ... (11 digits)
                if (d.length == 11 && d.startsWith("27")) out.add(d)
            }
            "1" -> {
                // NA-10 domestic
                if (d.length == 10) out.add("1" + d)
            }
            "44" -> {
                // UK domestic 07...
                if (d.length == 10 && d.startsWith("0")) out.add("44" + d.drop(1))
            }
        }
        out.add(d)
        return out
    }

    /** Human display: SA numbers as 0XX XXX XXXX, others as +digits. */
    fun display(digits: String, deviceCountry: String?): String {
        val cc = deviceCountry?.uppercase()?.takeIf { it.length == 2 }?.let { COUNTRY_CODE[it] }
        if (cc == "27") {
            val national = when {
                digits.length == 11 && digits.startsWith("27") -> {
                    val rest = digits.drop(2)
                    if (rest.firstOrNull() == '0') rest else "0$rest"
                }
                digits.length == 10 && digits.startsWith("0") -> digits
                else -> null
            }
            if (national != null) return groupSa(national)
        }
        return if (digits.length in 7..15) "+$digits" else digits
    }

    private fun groupSa(national: String): String {
        val d = national.filter { it.isDigit() }
        return when {
            // 08x / 07x mobile: 0XX XXX XXXX
            d.length == 10 && d.startsWith("0") -> "${d.take(3)} ${d.substring(3, 6)} ${d.substring(6)}"
            // 9 digits (no leading 0): XXX XXX XXX
            d.length == 9 -> "${d.take(3)} ${d.substring(3, 6)} ${d.substring(6)}"
            else -> d
        }
    }
}
