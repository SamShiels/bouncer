package com.sam.bouncer

import com.sam.bouncer.data.NumberNormalizer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NumberNormalizerTest {

    @Test
    fun `clean strips tel sip plus and dashes`() {
        assertEquals("15551234567", NumberNormalizer.clean("tel:+15551234567"))
        assertEquals("15551234567", NumberNormalizer.clean("+1 555 123-4567"))
        assertEquals("0111234567", NumberNormalizer.clean("tel:0111234567"))
        assertEquals("", NumberNormalizer.clean("tel:"))
        assertEquals("", NumberNormalizer.clean("call me back"))
        assertEquals("", NumberNormalizer.clean(null))
    }

    @Test
    fun `candidates exact for international input`() {
        assertEquals(setOf("27111234567"), NumberNormalizer.candidates("+27111234567", "ZA"))
        assertEquals(setOf("15551234567"), NumberNormalizer.candidates("tel:+15551234567", null))
    }

    @Test
    fun `candidates ZA local 10 digit expands to international`() {
        val c = NumberNormalizer.candidates("0111234567", "ZA")
        assertTrue(c.contains("27111234567"))
        assertTrue(c.contains("0111234567"))
    }

    @Test
    fun `candidates ZA 9 digit mobile expands`() {
        val c = NumberNormalizer.candidates("821234567", "ZA")
        assertTrue(c.contains("27821234567"))
        assertTrue(c.contains("821234567"))
    }

    @Test
    fun `candidates ZA 11 digit starting 27 unchanged`() {
        assertEquals(setOf("27111234567"), NumberNormalizer.candidates("27111234567", "ZA"))
    }

    @Test
    fun `candidates ZA 0027 international prefix form`() {
        val c = NumberNormalizer.candidates("0027111234567", "ZA")
        assertTrue(c.contains("27111234567"))
    }

    @Test
    fun `candidates US 10 digit expands`() {
        val c = NumberNormalizer.candidates("5551234567", "US")
        assertTrue(c.contains("15551234567"))
        assertTrue(c.contains("5551234567"))
    }

    @Test
    fun `candidates CA uses same NA-1 rules`() {
        val c = NumberNormalizer.candidates("4165551212", "CA")
        assertTrue(c.contains("14165551212"))
    }

    @Test
    fun `candidates GB 10 digit 0 leading expands`() {
        val c = NumberNormalizer.candidates("0201234567", "GB")
        assertTrue(c.contains("44201234567"))
        assertTrue(c.contains("0201234567"))
    }

    @Test
    fun `candidates GB mobile 11 digit 0 leading expands`() {
        val c = NumberNormalizer.candidates("07700900123", "GB")
        assertTrue(c.contains("447700900123"))
        assertTrue(c.contains("07700900123"))
    }

    @Test
    fun `unknown country keeps raw digits only`() {
        assertEquals(setOf("5551234567"), NumberNormalizer.candidates("5551234567", null))
    }

    @Test
    fun `null or empty handle gives no candidates`() {
        assertTrue(NumberNormalizer.candidates(null, "ZA").isEmpty())
        assertTrue(NumberNormalizer.candidates("  ", "ZA").isEmpty())
    }

    @Test
    fun `emergency numbers recognized`() {
        assertTrue(NumberNormalizer.isEmergency("112"))
        assertTrue(NumberNormalizer.isEmergency("tel:112"))
        assertTrue(NumberNormalizer.isEmergency("+2710111"))
        assertTrue(NumberNormalizer.isEmergency("911"))
        assertFalse(NumberNormalizer.isEmergency("27111"))
        assertFalse(NumberNormalizer.isEmergency(""))
        assertFalse(NumberNormalizer.isEmergency(null))
    }

    @Test
    fun `display SA local and international both format locally`() {
        assertEquals("011 123 4567", NumberNormalizer.display("27111234567", "ZA"))
        assertEquals("011 123 4567", NumberNormalizer.display("0111234567", "ZA"))
        assertEquals("082 123 4567", NumberNormalizer.display("27821234567", "ZA"))
    }

    @Test
    fun `display non-SA as plus digits`() {
        assertEquals("+27111234567", NumberNormalizer.display("27111234567", "US"))
        assertEquals("+15551234567", NumberNormalizer.display("15551234567", null))
    }

    @Test
    fun `display unknown length as-is`() {
        assertEquals("12345", NumberNormalizer.display("12345", "ZA"))
    }

    @Test
    fun `international SA local 10 digit 0 leading expands`() {
        assertEquals("27825550134", NumberNormalizer.international("082 555 0134", "ZA"))
        assertEquals("27111234567", NumberNormalizer.international("0111234567", "ZA"))
    }

    @Test
    fun `international SA 9 digit expands`() {
        assertEquals("27825550134", NumberNormalizer.international("825550134", "ZA"))
    }

    @Test
    fun `international SA already international passes through`() {
        assertEquals("27825550134", NumberNormalizer.international("27825550134", "ZA"))
        assertEquals("27111234567", NumberNormalizer.international("+27 11 123 4567", "ZA"))
    }

    @Test
    fun `international US 10 digit expands and pass through`() {
        assertEquals("15551234567", NumberNormalizer.international("5551234567", "US"))
        assertEquals("15551234567", NumberNormalizer.international("15551234567", "US"))
    }

    @Test
    fun `international GB local forms expand and pass through`() {
        assertEquals("447700900123", NumberNormalizer.international("07700900123", "GB"))
        assertEquals("447700900123", NumberNormalizer.international("7700900123", "GB"))
        assertEquals("447700900123", NumberNormalizer.international("447700900123", "GB"))
    }

    @Test
    fun `international other country strips one leading 0 and prepends dial code`() {
        assertEquals("4930123456", NumberNormalizer.international("030123456", "DE"))
        assertEquals("4930123456", NumberNormalizer.international("4930123456", "DE"))
        assertEquals("254712345678", NumberNormalizer.international("0712345678", "KE"))
    }

    @Test
    fun `international 00 international prefix reduces to bare digits`() {
        assertEquals("27825550134", NumberNormalizer.international("0027825550134", "ZA"))
    }

    @Test
    fun `international unknown country unchanged`() {
        assertEquals("5551234567", NumberNormalizer.international("5551234567", null))
        assertEquals("5551234567", NumberNormalizer.international("5551234567", "XX"))
        assertEquals("", NumberNormalizer.international("", "ZA"))
    }

    @Test
    fun `international plus-prefixed passes through with any country selected`() {
        assertEquals("27111234567", NumberNormalizer.international("+27 11 123 4567", "DE"))
        assertEquals("447700900123", NumberNormalizer.international("+44 7700 900123", "ZA"))
    }

    @Test
    fun `nationalToInternational maps explicit national forms`() {
        assertEquals("27871234567", NumberNormalizer.nationalToInternational("0871234567", "ZA"))
        assertEquals("27825550134", NumberNormalizer.nationalToInternational("825550134", "ZA"))
        assertEquals("447700900123", NumberNormalizer.nationalToInternational("07700900123", "GB"))
        assertEquals("447700900123", NumberNormalizer.nationalToInternational("7700900123", "GB"))
        assertEquals("15551234567", NumberNormalizer.nationalToInternational("5551234567", "US"))
    }

    @Test
    fun `nationalToInternational refuses to guess`() {
        // already international
        assertNull(NumberNormalizer.nationalToInternational("27871234567", "ZA"))
        assertNull(NumberNormalizer.nationalToInternational("447700900123", "GB"))
        // not a national form of that country
        assertNull(NumberNormalizer.nationalToInternational("112", "ZA"))
        assertNull(NumberNormalizer.nationalToInternational("07700900123", "ZA"))
        assertNull(NumberNormalizer.nationalToInternational("55512345678", "GB"))
        // unknown or missing country
        assertNull(NumberNormalizer.nationalToInternational("0871234567", null))
        assertNull(NumberNormalizer.nationalToInternational("0871234567", "XX"))
    }

    @Test
    fun `nameOf maps known codes and uppercases unknown`() {
        assertEquals("South Africa", NumberNormalizer.nameOf("ZA"))
        assertEquals("United States", NumberNormalizer.nameOf("us"))
        assertEquals("XX", NumberNormalizer.nameOf("XX"))
        assertEquals("", NumberNormalizer.nameOf(null))
    }

    @Test
    fun `COUNTRIES lists every known code with its dial code`() {
        assertTrue(NumberNormalizer.COUNTRIES.contains("ZA" to "27"))
        assertEquals(NumberNormalizer.COUNTRY_CODE.size, NumberNormalizer.COUNTRIES.size)
        NumberNormalizer.COUNTRIES.forEach { (iso, cc) ->
            assertEquals(2, iso.length)
            assertTrue(cc.isNotEmpty())
        }
    }

    @Test
    fun `displayExpanded expands SA local forms and groups them`() {
        assertEquals("082 555 0134", NumberNormalizer.displayExpanded("0825550134", "ZA"))
        assertEquals("082 555 0134", NumberNormalizer.displayExpanded("825550134", "ZA"))
        assertEquals("082 555 0134", NumberNormalizer.displayExpanded("tel:+27825550134", "ZA"))
    }

    @Test
    fun `displayExpanded expands a US 10 digit with the area code`() {
        assertEquals("+15551234567", NumberNormalizer.displayExpanded("5551234567", "US"))
    }

    @Test
    fun `displayExpanded leaves ambiguous numbers as display would`() {
        assertEquals("+825550134", NumberNormalizer.displayExpanded("825550134", "US"))
        assertEquals("+5551234567", NumberNormalizer.displayExpanded("5551234567", null))
    }

    @Test
    fun `displayExpanded unknown caller`() {
        assertEquals("Unknown caller", NumberNormalizer.displayExpanded(NumberNormalizer.UNKNOWN, "ZA"))
    }
}
