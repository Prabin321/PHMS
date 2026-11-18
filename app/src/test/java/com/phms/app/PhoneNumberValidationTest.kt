package com.phms.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PhoneNumberValidationTest {
    @Test
    fun usesTheSelectedRegionsNationalLengthAndFormattingRules() {
        assertEquals("(202) 555-0123", nationalPhoneNumber("+1 202 555 0123", "US"))
        assertEquals("+12025550123", validatedPhoneNumber("2025550123", "US")?.e164)
        for (input in listOf("202356127", "+1 202356127")) {
            assertEquals(INVALID_PHONE_MESSAGE, phoneNumberError(input, "US"))
            assertNull(nationalPhoneNumber(input, "US"))
            assertNull(validatedPhoneNumber(input, "US"))
        }

        // Kathmandu fixed lines can have eight national significant digits.
        assertEquals("01-4278000", nationalPhoneNumber("+977 1 427 8000", "NP"))
        assertEquals("+97714278000", validatedPhoneNumber("01-4278000", "NP")?.e164)
    }

    @Test
    fun formatsNationalDisplayAndCanonicalStorageForUsAndNepal() {
        assertEquals("(254) 625-5368", nationalPhoneNumber("2546255368", "US"))
        assertEquals("+12546255368", validatedPhoneNumber("(254) 625-5368", "US")?.e164)
        assertEquals("+12546255368", validatedPhoneNumber("+1 (254) 625-5368", "US")?.e164)

        assertEquals("984-1234567", nationalPhoneNumber("+977 9841234567", "NP"))
        assertEquals("+9779841234567", validatedPhoneNumber("984-1234567", "NP")?.e164)
        assertEquals("+9779841234567", validatedPhoneNumber("+977 9841234567", "NP")?.e164)
    }

    @Test
    fun explainsWrongRegionAndKeepsExtensionsSeparateFromCanonicalStorage() {
        assertEquals(PHONE_REGION_MISMATCH_MESSAGE, phoneNumberError("+977 9841234567", "US"))
        assertEquals(PHONE_REGION_MISMATCH_MESSAGE, phoneNumberError("+1 416 555 0101", "US"))
        assertNull(validatedPhoneNumber("+977 9841234567", "US"))
        assertNull(phoneNumberError("2546255368 ext. 42", "US"))
        assertEquals(
            ValidatedPhoneNumber("+12546255368", "42"),
            validatedPhoneNumber("2546255368 ext. 42", "US")
        )
        assertEquals("(254) 625-5368 ext. 42", nationalPhoneNumber("+12546255368 ext. 42", "US"))
    }

    @Test
    fun displayOffsetsKeepTheSubscriberDigitsAlignedWhenTheCallingCodeIsHidden() {
        val raw = "+1 2546255368"
        val shown = "(254) 625-5368"
        val offsets = PhoneDisplayOffsets(raw, shown)
        assertEquals(raw.indexOf('2'), offsets.transformedToOriginal(0) + 1)
        assertEquals(raw.indexOf('2') + 1, offsets.transformedToOriginal(shown.indexOf('2') + 1))
        assertEquals(shown.indexOf('4') + 1, offsets.originalToTransformed(raw.indexOf('4') + 1))
        assertEquals(raw.length, offsets.transformedToOriginal(shown.length))
        assertEquals(shown.length, offsets.originalToTransformed(raw.length))

        val nepalRaw = "+977 9841234567"
        val nepalShown = "984-1234567"
        val nepal = PhoneDisplayOffsets(nepalRaw, nepalShown)
        assertEquals(nepalRaw.lastIndexOf('9') + 1, nepal.transformedToOriginal(1))
        assertEquals(nepalRaw.length, nepal.transformedToOriginal(nepalShown.length))
    }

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
