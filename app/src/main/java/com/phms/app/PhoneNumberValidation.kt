package com.phms.app

import com.google.i18n.phonenumbers.NumberParseException
import com.google.i18n.phonenumbers.PhoneNumberUtil

internal const val INVALID_PHONE_MESSAGE = "Enter a valid phone number for the selected country or region"

internal fun phoneDialingCodeForRegion(region: String): String? =
    PhoneNumberUtil.getInstance().getCountryCodeForRegion(region).takeIf { it != 0 }?.let { "+$it" }

internal fun isValidPhoneNumber(value: String, region: String): Boolean {
    if (value.isBlank()) return false
    val phoneNumbers = PhoneNumberUtil.getInstance()
    return try {
        val number = phoneNumbers.parse(value.trim(), region)
        phoneNumbers.isValidNumberForRegion(number, region)
    } catch (_: NumberParseException) {
        false
    }
}
