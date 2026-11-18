package com.phms.app

import com.google.i18n.phonenumbers.NumberParseException
import com.google.i18n.phonenumbers.PhoneNumberUtil
import com.google.i18n.phonenumbers.Phonenumber.PhoneNumber

internal const val INVALID_PHONE_MESSAGE = "Enter a valid phone number for the selected country or region"
internal const val PHONE_REGION_MISMATCH_MESSAGE =
    "This number is valid for a different country or region. Change the selection or edit the number."

internal fun phoneDialingCodeForRegion(region: String): String? =
    PhoneNumberUtil.getInstance().getCountryCodeForRegion(region).takeIf { it != 0 }?.let { "+$it" }

internal fun isValidPhoneNumber(value: String, region: String): Boolean =
    phoneNumberError(value, region) == null

internal fun phoneNumberError(value: String, region: String): String? {
    val phones = PhoneNumberUtil.getInstance()
    val number = parsePhoneNumber(value, region) ?: return INVALID_PHONE_MESSAGE
    return when {
        phones.isValidNumberForRegion(number, region) -> null
        phones.isValidNumber(number) -> PHONE_REGION_MISMATCH_MESSAGE
        else -> INVALID_PHONE_MESSAGE
    }
}

internal data class ValidatedPhoneNumber(val e164: String, val extension: String?)

internal fun validatedPhoneNumber(value: String, region: String): ValidatedPhoneNumber? {
    val phones = PhoneNumberUtil.getInstance()
    val number = parsePhoneNumber(value, region) ?: return null
    if (!phones.isValidNumberForRegion(number, region)) return null
    return ValidatedPhoneNumber(
        e164 = phones.format(number, PhoneNumberUtil.PhoneNumberFormat.E164),
        extension = number.extension.takeIf { number.hasExtension() }
    )
}

internal fun nationalPhoneNumber(value: String, region: String): String? {
    val phones = PhoneNumberUtil.getInstance()
    val number = parsePhoneNumber(value, region) ?: return null
    if (!phones.isValidNumberForRegion(number, region)) return null
    return phones.format(number, PhoneNumberUtil.PhoneNumberFormat.NATIONAL)
}

private fun parsePhoneNumber(value: String, region: String): PhoneNumber? =
    try {
        PhoneNumberUtil.getInstance().parse(value.trim(), region)
    } catch (_: NumberParseException) {
        null
    }
