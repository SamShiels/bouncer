package com.sam.phoneshield

import com.sam.phoneshield.data.NumberNormalizer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
}
