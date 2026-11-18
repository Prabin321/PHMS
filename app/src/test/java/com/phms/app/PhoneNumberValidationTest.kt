package com.phms.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PhoneNumberValidationTest {
    @Test
    fun acceptsNationalAndInternationalNotationForTheSelectedRegion() {
        assertTrue(isValidPhoneNumber("202-555-0101", "US"))
        assertTrue(isValidPhoneNumber(" +1 202 555 0101 ", "US"))
        assertTrue(isValidPhoneNumber("9841234567", "NP"))
        assertTrue(isValidPhoneNumber("+977 9841234567", "NP"))
        assertTrue(isValidPhoneNumber("020 7946 0018", "GB"))
        assertEquals("+977", phoneDialingCodeForRegion("NP"))
    }

    @Test
    fun rejectsWrongRegionIncludingRegionsThatShareADialingCode() {
        assertFalse(isValidPhoneNumber("+977 9841234567", "US"))
        assertTrue(isValidPhoneNumber("+1 416 555 0101", "CA"))
        assertFalse(isValidPhoneNumber("+1 416 555 0101", "US"))
    }

    @Test
    fun rejectsBlankMalformedAndTooShortValues() {
        assertFalse(isValidPhoneNumber("", "US"))
        assertFalse(isValidPhoneNumber("abc", "US"))
        assertFalse(isValidPhoneNumber("555-0100", "US"))
        assertFalse(isValidPhoneNumber("202-555-0101", "ZZ"))
    }
}
