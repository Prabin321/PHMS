package com.phms.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

class PhoneCountryPickerTest {
    private val countries = loadPhoneCountries(Locale.US)

    @Test
    fun findsNepalByNameOrDialingCode() {
        for (query in listOf("nepal", "+977", "977")) {
            val nepal = filterPhoneCountries(countries, query).single()
            assertEquals("NP", nepal.region)
            assertEquals("+977", nepal.dialingCode)
            assertEquals("🇳🇵", nepal.flag)
        }
    }

    @Test
    fun keepsCountriesWithSharedDialingCodesSeparate() {
        val results = filterPhoneCountries(countries, "+1").filter { it.dialingCode == "+1" }
        val unitedStates = results.single { it.region == "US" }
        assertEquals("United States", unitedStates.name)
        assertEquals("🇺🇸", unitedStates.flag)
        assertTrue(results.any { it.region == "CA" && it.name == "Canada" })
    }
}
