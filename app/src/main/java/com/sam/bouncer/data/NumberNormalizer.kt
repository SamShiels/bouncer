package com.sam.bouncer.data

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

    /** Placeholder logged for calls that arrive with no handle (private). */
    const val UNKNOWN = "unknown"

    val COUNTRY_CODE = mapOf(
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

    private val COUNTRY_NAMES = mapOf(
        "ZA" to "South Africa",
        "US" to "United States",
        "CA" to "Canada",
        "GB" to "United Kingdom",
        "DE" to "Germany",
        "FR" to "France",
        "IN" to "India",
        "AU" to "Australia",
        "BR" to "Brazil",
        "NG" to "Nigeria",
        "KE" to "Kenya",
        "GH" to "Ghana",
        "TZ" to "Tanzania",
        "ZW" to "Zimbabwe",
        "NA" to "Namibia",
        "BW" to "Botswana",
        "MZ" to "Mozambique",
    )

    /** ISO code to dial code, for pickers (ZA first, as in [COUNTRY_CODE]). */
    val COUNTRIES: List<Pair<String, String>>
        get() = COUNTRY_CODE.entries.map { (iso, cc) -> iso to cc }

    /** "ZA" to "South Africa"; unknown codes are shown upper-cased. */
    fun nameOf(iso: String?): String =
        COUNTRY_NAMES[iso?.trim()?.uppercase().orEmpty()] ?: iso.orEmpty().uppercase()

    /** Digits only; strips `tel:`/`sip:` schemes, '+', spaces, dashes, parens. */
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
     * Candidate digit strings for [handle], given the device's [deviceCountry]
     * (ISO country, e.g. "ZA") if known.
     *
     * Handles arrive in whatever form the network presents them — bare
     * numbers or URIs ("tel:+27 82 555 0134", "tel:082 555 0134",
     * "sip:0825550134"), with or without spaces and dashes. The scheme is
     * stripped before deciding whether the number is international, and
     * only digits matter afterwards. Always includes the raw digits so an
     * already-international number matches itself.
     *
     * A national number (no leading '+' or '00') can only be expanded to
     * international form when [deviceCountry] is known — the same digit
     * string is a different number in different countries, so guessing is
     * not an option.
     */
    fun candidates(handle: String?, deviceCountry: String?): Set<String> {
        val raw = stripScheme(handle?.trim()) ?: return emptySet()
        val plus = raw.trimStart().startsWith("+")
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
                // UK domestic with leading 0 (10-digit landline, 11-digit mobile)
                if (d.length in 10..11 && d.startsWith("0")) out.add("44" + d.drop(1))
                // UK domestic without 0 (10 digits, e.g. 7700900123)
                if (d.length == 10 && !d.startsWith("0")) out.add("44" + d)
                // UK international without '+': 44 ... (12 digits)
                if (d.length == 12 && d.startsWith("44")) out.add(d)
            }
        }
        out.add(d)
        return out
    }

    /**
     * Convert a typed-in number to full international digits for
     * [countryCode] (ISO, e.g. "ZA") — the inverse of what [candidates]
     * does on the wire. Used when the user blocks a number: type
     * `082 555 0134` with South Africa selected, get `27825550134`.
     *
     *  - numbers already in international form (leading '+', or starting
     *    with the dial code) pass through unchanged;
     *  - `00` international-prefixed input is reduced to bare digits;
     *  - known countries use their national conventions (SA 0XX… / 9-digit,
     *    NA-1 10-digit, GB 0x…);
     *  - any other country: strip one leading 0, prepend the dial code;
     *  - unknown country: unchanged.
     */
    fun international(digits: String, countryCode: String?): String {
        val plus = digits.trimStart().startsWith("+")
        val d = clean(digits)
        if (d.isEmpty()) return ""
        if (plus) return d
        if (d.startsWith("00")) {
            val rest = d.removePrefix("00")
            return if (rest.isEmpty()) "" else rest
        }
        val cc = countryCode?.uppercase()?.takeIf { it.length == 2 }?.let { COUNTRY_CODE[it] }
        return when (cc) {
            null -> d
            "27" -> when {
                d.length == 10 && d.startsWith("0") -> "27" + d.drop(1)
                d.length == 9 -> "27" + d
                d.length == 11 && d.startsWith("27") -> d
                else -> d
            }
            "1" -> when {
                d.length == 10 -> "1" + d
                d.length == 11 && d.startsWith("1") -> d
                else -> d
            }
            "44" -> when {
                d.length in 10..11 && d.startsWith("0") -> "44" + d.drop(1)
                d.length == 10 -> "44" + d
                d.length == 12 && d.startsWith("44") -> d
                else -> d
            }
            else -> if (d.length > cc.length && d.startsWith(cc)) d else cc + d.removePrefix("0")
        }
    }

    /**
     * Conservative inverse of [international]: returns the international
     * form only when [digits] provably matches [countryCode]'s national
     * convention — never the catch-all "prepend the dial code" heuristic,
     * which would rewrite numbers whose meaning can't be established.
     * Used to migrate rows stored before country-aware writes; returns
     * null for anything that is already international or ambiguous.
     */
    fun nationalToInternational(digits: String, countryCode: String?): String? {
        val d = clean(digits)
        if (d.isEmpty() || d.startsWith("00")) return null
        val cc = countryCode?.uppercase()?.takeIf { it.length == 2 }?.let { COUNTRY_CODE[it] }
            ?: return null
        return when (cc) {
            "27" -> when {
                d.length == 10 && d.startsWith("0") -> "27" + d.drop(1)
                d.length == 9 -> "27" + d
                else -> null
            }
            "1" -> if (d.length == 10) "1" + d else null
            "44" -> when {
                d.length in 10..11 && d.startsWith("0") -> "44" + d.drop(1)
                d.length == 10 && !d.startsWith("0") -> "44" + d
                else -> null
            }
            else -> null
        }
    }

    /** Drop a leading `tel:`/`sip:` scheme; null in, null out. */
    private fun stripScheme(s: String?): String? {
        if (s.isNullOrEmpty()) return null
        return when {
            s.startsWith("tel:", ignoreCase = true) -> s.removePrefix("tel:")
            s.startsWith("sip:", ignoreCase = true) -> s.removePrefix("sip:")
            else -> s
        }
    }

    /** Human display: SA numbers as 0XX XXX XXXX, others as +digits. */
    fun display(digits: String, deviceCountry: String?): String {
        if (digits == UNKNOWN) return "Unknown caller"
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

    /**
     * [display], but first conservatively expands a national form to its
     * international form ([nationalToInternational]) so the displayed
     * number carries its area code: "0825550134" on a South African phone
     * shows as "082 555 0134", "5551234567" in the US as "+15551234567",
     * "+27…" input passes through, and ambiguous numbers are left as
     * [display] would show them. Used to prefill the add-number dialog
     * from a Ledger row, so the row text and the dialog text match.
     */
    fun displayExpanded(digits: String, deviceCountry: String?): String {
        if (digits == UNKNOWN) return display(digits, deviceCountry)
        val d = clean(digits)
        if (d.isEmpty()) return display(digits, deviceCountry)
        val intl = nationalToInternational(d, deviceCountry) ?: d
        return display(intl, deviceCountry)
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
