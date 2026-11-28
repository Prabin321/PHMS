package com.phms.app.monitoring

import com.google.i18n.phonenumbers.NumberParseException
import com.google.i18n.phonenumbers.PhoneNumberUtil
import com.phms.app.data.DoctorValidation

/*
 * Designee Delivery Stage 1 (pure; no schema). Who may receive a designee (emergency contact)
 * alert, on which channel, and for which events. Contact storage does not exist yet: the
 * [DesigneeDirectory] contract is what a future Room implementation (a v12 table or `care_records`
 * rows; a team decision) must satisfy. Until then production code uses [DesigneeDirectory.NONE],
 * so no designee delivery is ever planned. See docs/engineering.md, "Designee Delivery Stage 1".
 *
 * Nothing here sends anything. The SRA's device-app constraint means a designee delivery is a
 * user-initiated handoff to the device's own SMS or e-mail app ([DesigneeHandoffProcessor]).
 */

/**
 * One stored designee contact, exactly as the owner-scoped [DesigneeDirectory] returned it.
 * Untrusted: every field is validated by [DesigneeEligibility] before use, and a malformed
 * contact is excluded rather than failing the caller.
 *
 * - [contactId]: the stable, opaque stored id. Delivery identities use only this
 *   (`contact:{id}`), never a phone number or e-mail address.
 * - [phoneE164] / [email]: destinations. Never logged, and never part of an identity, key or event.
 * - [smsConsentAt] / [emailConsentAt]: when the owner recorded that this contact agreed to receive
 *   PHMS alerts on that channel; null means that channel is not allowed. The two are independent.
 * - [revokedAt]: non-null once the contact was revoked (kept so earlier deliveries stay explainable).
 */
internal data class DesigneeContact(
    val ownerId: Long,
    val contactId: Long,
    val phoneE164: String?,
    val email: String?,
    val smsConsentAt: Long?,
    val emailConsentAt: Long?,
    val revokedAt: Long?
) {
    /** Destinations are deliberately left out, so a contact can never leak through a log or a test failure message. */
    override fun toString(): String = "DesigneeContact(contact=$contactId)"
}

/**
 * The authoritative, owner-scoped source of designee contacts. A future Room implementation must:
 * - select by an owner predicate (`WHERE userId = :ownerId`), never by contact id alone, so a
 *   foreign contact id can never be returned for an owner;
 * - include revoked contacts (callers exclude them) and return the stored values unmodified;
 * - when used while recording an event, read inside that event's Room transaction;
 * - throw [MonitoringStorageUnavailable] (and nothing else) for a storage failure.
 *
 * Callers still verify that every returned contact names the requested owner and id, so even a
 * faulty implementation cannot authorize another account's contact.
 */
internal interface DesigneeDirectory {
    /** Every designee contact stored for [ownerId], revoked ones included. */
    suspend fun contactsOf(ownerId: Long): List<DesigneeContact>

    /** Contact [contactId] only if it is stored for [ownerId]; null if it is missing or belongs to another account. */
    suspend fun contact(ownerId: Long, contactId: Long): DesigneeContact?

    companion object {
        /** No contact storage exists yet (Stage 1): nobody is a designee, so nothing is planned. */
        val NONE: DesigneeDirectory = object : DesigneeDirectory {
            override suspend fun contactsOf(ownerId: Long): List<DesigneeContact> = emptyList()
            override suspend fun contact(ownerId: Long, contactId: Long): DesigneeContact? = null
        }
    }
}

/** A storage failure in a Monitoring port (directory or delivery attempts). Carries no ids, destinations or health data. */
internal class MonitoringStorageUnavailable(cause: Throwable? = null) : RuntimeException("Monitoring storage unavailable", cause)

/** Why a scheduled dose was recorded as missed (known to the caller that records the event, not stored in it). */
internal enum class MissedDoseCause {
    /** Reminders went unanswered (`Missed (unacknowledged)`): MON-003's "still not consumed". */
    NOT_ACKNOWLEDGED,

    /** The owner recorded the dose as missed (`Missed (self-reported)`). */
    SELF_REPORTED
}

/**
 * Which Monitoring events notify designees (SRA MON-002, MON-003, MON-004, COMM-005).
 *
 * - Vital Signs out of limits: yes.
 * - Medication conflicts: only when the source classifies the pair as life-threatening. Moderate
 *   demonstration conflicts never reach designees unless a later approved requirement says so.
 * - Missed doses: when reminders went unanswered. A self-reported miss notifies designees only if
 *   [selfReportedMissedDoses] is explicitly enabled (an open team decision; off by default). An
 *   unknown cause is treated as not eligible.
 */
internal data class DesigneeAlertPolicy(val selfReportedMissedDoses: Boolean = false) {
    fun notifiesDesignees(event: MonitoringEvent, missedDoseCause: MissedDoseCause? = null): Boolean {
        require(missedDoseCause == null || event is MonitoringEvent.MissedDose) { "A missed-dose cause for another event type" }
        return when (event) {
            is MonitoringEvent.VitalOutOfLimit -> true
            is MonitoringEvent.MedicationConflict -> event.classification.lifeThreateningPerSource
            is MonitoringEvent.MissedDose -> when (missedDoseCause) {
                MissedDoseCause.NOT_ACKNOWLEDGED -> true
                MissedDoseCause.SELF_REPORTED -> selfReportedMissedDoses
                null -> false
            }
        }
    }
}

/** Validation and canonical form of designee destinations. Results are never logged. */
internal object DesigneeDestinations {
    private const val MAX_EMAIL_LENGTH = 254

    /**
     * The canonical E.164 number if [phoneE164] is a valid number stored in canonical E.164 form
     * (`+` and digits, as `validatedPhoneNumber` produces) with no extension; otherwise null.
     */
    fun sms(phoneE164: String?): String? {
        if (phoneE164 == null || !phoneE164.matches(Regex("""\+[1-9][0-9]{6,14}"""))) return null
        val phones = PhoneNumberUtil.getInstance()
        val number = try {
            phones.parse(phoneE164, "ZZ")
        } catch (_: NumberParseException) {
            return null
        }
        if (number.hasExtension() || !phones.isValidNumber(number)) return null
        return phones.format(number, PhoneNumberUtil.PhoneNumberFormat.E164).takeIf { it == phoneE164 }
    }

    /** The trimmed address if [email] is one valid address under the app's existing e-mail rule; otherwise null. */
    fun email(email: String?): String? {
        val value = email?.trim() ?: return null
        if (value.isEmpty() || value.length > MAX_EMAIL_LENGTH || value.count { it == '@' } != 1) return null
        return value.takeIf { DoctorValidation.emailError(it) == null }
    }

    /** Destination for [channel] of [contact], or null when missing or invalid. */
    fun of(contact: DesigneeContact, channel: DeliveryChannel): String? = when (channel) {
        DeliveryChannel.DESIGNEE_SMS -> sms(contact.phoneE164)
        DeliveryChannel.DESIGNEE_EMAIL -> email(contact.email)
        DeliveryChannel.LOCAL_NOTIFICATION -> throw IllegalArgumentException("Not a designee channel")
    }
}

/** Whether one contact may receive one channel's delivery for one event. */
internal sealed interface DesigneeChannelDecision {
    class Eligible(val destination: String) : DesigneeChannelDecision {
        override fun toString(): String = "Eligible"
    }

    data class Ineligible(val code: SkipCode) : DesigneeChannelDecision
}

/**
 * The one eligibility rule, used both when an event's deliveries are planned and again immediately
 * before a handoff (so revocation, deletion, a lost channel or an edited address in between is
 * honored). Fail closed, in this order:
 * 1. the contact exists and is stored for [ownerId] (the event's persisted owner) under [contactId],
 *    otherwise [SkipCode.DESIGNEE_NOT_AUTHORIZED];
 * 2. not revoked, otherwise [SkipCode.DESIGNEE_OPTED_OUT];
 * 3. the channel's consent was recorded at or before the event's detection time [detectedAt],
 *    otherwise [SkipCode.DESIGNEE_OPTED_OUT] (no consent, or consent given only after the event:
 *    no historical backfill);
 * 4. a valid destination for the channel, otherwise [SkipCode.NO_ADDRESS_FOR_CHANNEL].
 */
internal object DesigneeEligibility {
    fun decide(contact: DesigneeContact?, ownerId: Long, contactId: Long, channel: DeliveryChannel, detectedAt: Long): DesigneeChannelDecision {
        require(channel.reachesDesignee) { "Not a designee channel" }
        if (contact == null || ownerId <= 0 || contactId <= 0 || contact.ownerId != ownerId || contact.contactId != contactId) {
            return DesigneeChannelDecision.Ineligible(SkipCode.DESIGNEE_NOT_AUTHORIZED)
        }
        if (contact.revokedAt != null) return DesigneeChannelDecision.Ineligible(SkipCode.DESIGNEE_OPTED_OUT)
        val consentAt = if (channel == DeliveryChannel.DESIGNEE_SMS) contact.smsConsentAt else contact.emailConsentAt
        if (consentAt == null || consentAt > detectedAt) return DesigneeChannelDecision.Ineligible(SkipCode.DESIGNEE_OPTED_OUT)
        val destination = DesigneeDestinations.of(contact, channel) ?: return DesigneeChannelDecision.Ineligible(SkipCode.NO_ADDRESS_FOR_CHANNEL)
        return DesigneeChannelDecision.Eligible(destination)
    }
}
