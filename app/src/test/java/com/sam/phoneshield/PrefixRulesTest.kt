package com.sam.phoneshield

import com.sam.phoneshield.data.PrefixRules
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PrefixRulesTest {

    @Test
    fun `all of 087 range is premium`() {
        for (x in 0..9) {
            assertTrue("087$x should be premium", PrefixRules.isPremium("2787${x}012345"))
        }
    }

    @Test
    fun `091 and 092 are premium`() {
        assertTrue(PrefixRules.isPremium("27910123456"))
        assertTrue(PrefixRules.isPremium("27929999999"))
    }

    @Test
    fun `other NDCs are not premium`() {
        assertFalse(PrefixRules.isPremium("27111234567")) // Johannesburg
        assertFalse(PrefixRules.isPremium("27211234567")) // Cape Town
        assertFalse(PrefixRules.isPremium("27311234567")) // Durban
        assertFalse(PrefixRules.isPremium("27821234567")) // MTN mobile
        assertFalse(PrefixRules.isPremium("27831234567")) // Vodacom mobile
        assertFalse(PrefixRules.isPremium("27841234567")) // Cell C
        assertFalse(PrefixRules.isPremium("27101234567"))
    }

    @Test
    fun `non SA numbers are not premium`() {
        assertFalse(PrefixRules.isPremium("15551234567"))
        assertFalse(PrefixRules.isPremium("44201234567"))
    }

    @Test
    fun `too short is not premium`() {
        assertFalse(PrefixRules.isPremium("2787"))
    }
}
