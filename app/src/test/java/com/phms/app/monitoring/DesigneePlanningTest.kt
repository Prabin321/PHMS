package com.phms.app.monitoring

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** Designee Delivery Stage 1: per-contact, per-channel planning (fictional contacts only). */
class DesigneePlanningTest {
    private val t = 1_795_000_000_000L
    private val vital = MonitoringEvent.VitalOutOfLimit(1, 42, 0, "HEART_RATE", t - 1_000, t)
    private val sms = DeliveryChannel.DESIGNEE_SMS
    private val email = DeliveryChannel.DESIGNEE_EMAIL

    private fun keys(event: MonitoringEvent, vararg contacts: DesigneeContact, cause: MissedDoseCause? = null) =
        EventDeliveryPlan.forEvent(event, authorized(event, *contacts, cause = cause)).deliveries.map { it.targetKey }

    private fun conflict(entry: String, lifeThreatening: Boolean) = MonitoringEvent.MedicationConflict(
        1, ConflictTrigger.AtDoseTime(40), MedicationPair.of(MedicationId(3), MedicationId(9)),
        AlertBasis.SourceClassification(DemoInteractionSource.ref, entry, lifeThreatening), t - 5, t
    )

    @Test
    fun smsOnlyEmailOnlyBothAndNeitherAreIndependentPerContact() {
        val designees = authorized(vital, contact(1, 5, email = false), contact(1, 6, sms = false), contact(1, 7), contact(1, 8, sms = false, email = false))
        assertEquals(mapOf(5L to setOf(sms), 6L to setOf(email), 7L to setOf(sms, email)), designees.channelsByContact)
        assertEquals(
            listOf("LOCAL_NOTIFICATION|owner", "DESIGNEE_SMS|contact:5", "DESIGNEE_EMAIL|contact:6", "DESIGNEE_SMS|contact:7", "DESIGNEE_EMAIL|contact:7"),
            EventDeliveryPlan.forEvent(vital, designees).deliveries.map { it.targetKey }
        )
    }

    @Test
    fun revokedForeignAndInvalidContactsAreExcluded() {
        assertEquals(listOf("LOCAL_NOTIFICATION|owner"), keys(vital, contact(1, 5, revokedAt = t - 10))) // Revoked before the event.
        assertEquals(listOf("LOCAL_NOTIFICATION|owner"), keys(vital, contact(1, 5, revokedAt = t + 10))) // Any revocation counts.
        // An owner-scoped directory never returns Bob's contact for Alice.
        assertEquals(listOf("LOCAL_NOTIFICATION|owner"), keys(vital, contact(2, 5)))
        // A faulty directory that ignores the owner predicate still cannot authorize Bob's contact.
        val leaky = object : DesigneeDirectory {
            override suspend fun contactsOf(ownerId: Long) = listOf(stored(2, 5), stored(1, 6))
            override suspend fun contact(ownerId: Long, contactId: Long) = stored(2, contactId)
        }
        assertEquals(setOf(6L), runBlocking { AuthorizedDesignees.resolve(leaky, vital) }.contactIds)
        assertTrue(authorized(vital, contact(1, 0), contact(1, -3)).contactIds.isEmpty()) // Invalid ids.
    }

    @Test
    fun missingOrInvalidDestinationsExcludeOnlyThatChannel() {
        val invalidPhones = listOf(null, "", "2025550101", "+1 202 555 0101", "+1202555010", "+12025550101;ext=5", "+0123456789", "tel:+12025550101")
        for (phone in invalidPhones) {
            assertEquals(phone.toString(), mapOf(5L to setOf(email)), authorized(vital, contact(1, 5, phone = phone)).channelsByContact)
        }
        val invalidEmails = listOf(null, " ", "not-an-email", "a@b@example.test", "a,b@example.test", "a b@example.test", "x@localhost",
            ".a@example.test", "a..b@example.test", "a@example.test\nBcc: b@example.test", "a".repeat(250) + "@example.test")
        for (address in invalidEmails) {
            assertEquals(address.toString(), mapOf(5L to setOf(sms)), authorized(vital, contact(1, 5, address = address)).channelsByContact)
        }
        assertTrue(authorized(vital, contact(1, 5, phone = null, address = "bad")).contactIds.isEmpty())
        assertEquals("+12025550101", DesigneeDestinations.sms("+12025550101"))
        assertEquals("designee5@example.test", DesigneeDestinations.email("  designee5@example.test "))
    }

    @Test
    fun duplicateContactsAndDestinationsProduceOneDeliveryEach() {
        // The same row twice is one contact.
        assertEquals(listOf("LOCAL_NOTIFICATION|owner", "DESIGNEE_SMS|contact:5", "DESIGNEE_EMAIL|contact:5"), keys(vital, contact(1, 5), contact(1, 5)))
        // The same id with different values is inconsistent: excluded entirely (fail closed).
        assertEquals(listOf("LOCAL_NOTIFICATION|owner"), keys(vital, contact(1, 5), contact(1, 5, sms = false)))
        // Two contacts sharing a number (or an address, case-insensitively): only the lowest id gets that channel.
        val shared = authorized(vital, contact(1, 9, phone = PHONES[0], address = "Same@Example.test"), contact(1, 4, phone = PHONES[0], address = "same@example.test"))
        assertEquals(mapOf(4L to setOf(sms, email)), shared.channelsByContact)
        val plan = EventDeliveryPlan.forEvent(vital, authorized(vital, contact(1, 5), contact(1, 5), contact(1, 6)))
        assertEquals(plan.deliveries.distinct(), plan.deliveries)
    }

    @Test
    fun onlyApprovedEventTypesReachDesignees() {
        val both = listOf("LOCAL_NOTIFICATION|owner", "DESIGNEE_SMS|contact:5", "DESIGNEE_EMAIL|contact:5")
        val ownerOnly = listOf("LOCAL_NOTIFICATION|owner")
        val missed = MonitoringEvent.MissedDose(1, 7, t - 5, t)
        assertEquals(both, keys(vital, contact(1, 5)))
        assertEquals(both, keys(conflict("pdi-1", lifeThreatening = true), contact(1, 5))) // Life-threatening demo conflict.
        assertEquals(ownerOnly, keys(conflict("pdi-4", lifeThreatening = false), contact(1, 5))) // Moderate: owner only.
        assertEquals(both, keys(missed, contact(1, 5), cause = MissedDoseCause.NOT_ACKNOWLEDGED))
        assertEquals(ownerOnly, keys(missed, contact(1, 5), cause = MissedDoseCause.SELF_REPORTED)) // Off unless decided.
        assertEquals(ownerOnly, keys(missed, contact(1, 5))) // Unknown cause: fail closed.
        val enabled = DesigneeAlertPolicy(selfReportedMissedDoses = true)
        assertTrue(enabled.notifiesDesignees(missed, MissedDoseCause.SELF_REPORTED))
        assertFalse(DesigneeAlertPolicy().notifiesDesignees(missed, MissedDoseCause.SELF_REPORTED))
        assertThrows(IllegalArgumentException::class.java) { DesigneeAlertPolicy().notifiesDesignees(vital, MissedDoseCause.SELF_REPORTED) }
    }

    @Test
    fun consentGivenAfterTheEventIsNeverBackfilled() {
        assertEquals(listOf("LOCAL_NOTIFICATION|owner"), keys(vital, contact(1, 5, consentAt = t + 1)))
        assertEquals(3, keys(vital, contact(1, 5, consentAt = t)).size) // Consent at the detection time counts.
        // Per channel: SMS agreed before the event, e-mail only afterwards.
        val mixed = DesigneeContact(1, 5, PHONES[0], emailOf(5), smsConsentAt = t - 1, emailConsentAt = t + 1, revokedAt = null)
        assertEquals(mapOf(5L to setOf(sms)), authorized(vital, mixed).channelsByContact)
    }

    @Test
    fun ownerNotificationPlanIsUnchangedAndIdentitiesCarryNoDestination() {
        val local = DeliveryIdentity(vital.identity, DeliveryChannel.LOCAL_NOTIFICATION, Recipient.Owner)
        assertEquals(listOf(local), EventDeliveryPlan.forEvent(vital, AuthorizedDesignees.none(1)).deliveries)
        assertEquals(listOf(local), EventDeliveryPlan.forEvent(vital, runBlocking { AuthorizedDesignees.resolve(DesigneeDirectory.NONE, vital) }).deliveries)
        val plan = EventDeliveryPlan.forEvent(vital, authorized(vital, contact(1, 5), contact(1, 6)))
        assertEquals(local, plan.deliveries.first())
        // Designee deliveries never produce a device notification.
        val tokens = plan.deliveries.map { AttemptToken(it, 1) }
        assertEquals(listOf(AttemptToken(local, 1)), LocalNotificationPlan.forClaimed(tokens)!!.covers)
        val text = plan.deliveries.joinToString { it.targetKey + it.toString() }
        for (secret in PHONES + listOf("2025550101", "@", "example")) assertFalse(secret, text.contains(secret))
        assertThrows(IllegalArgumentException::class.java) { EventDeliveryPlan.forEvent(vital, AuthorizedDesignees.none(2)) }
    }

    @Test
    fun eligibilityIsCheckedAgainstThePersistedOwnerAndContactId() {
        val alice = contact(1, 5)
        assertTrue(DesigneeEligibility.decide(alice, 1, 5, sms, t) is DesigneeChannelDecision.Eligible)
        assertEquals(DesigneeChannelDecision.Ineligible(SkipCode.DESIGNEE_NOT_AUTHORIZED), DesigneeEligibility.decide(null, 1, 5, sms, t))
        assertEquals(DesigneeChannelDecision.Ineligible(SkipCode.DESIGNEE_NOT_AUTHORIZED), DesigneeEligibility.decide(alice, 2, 5, sms, t)) // Packaged under another owner.
        assertEquals(DesigneeChannelDecision.Ineligible(SkipCode.DESIGNEE_NOT_AUTHORIZED), DesigneeEligibility.decide(alice, 1, 6, sms, t)) // Another id's row.
        assertThrows(IllegalArgumentException::class.java) { DesigneeEligibility.decide(alice, 1, 5, DeliveryChannel.LOCAL_NOTIFICATION, t) }
    }

    @Test
    fun aDirectoryFailurePropagatesSoTheRecordingTransactionRollsBack() {
        val failing = FakeDesigneeDirectory(contact(1, 5)).also { it.failing = true }
        assertThrows(MonitoringStorageUnavailable::class.java) { runBlocking { AuthorizedDesignees.resolve(failing, vital) } }
        // An ineligible event never consults the directory.
        assertTrue(runBlocking { AuthorizedDesignees.resolve(failing, conflict("pdi-4", false)) }.contactIds.isEmpty())
    }

    @Test
    fun contactsAndDecisionsNeverPrintDestinations() {
        val c = contact(1, 5)
        val printed = c.toString() + DesigneeEligibility.decide(c, 1, 5, sms, t) + DesigneeEligibility.decide(c, 1, 5, email, t) +
            ComposerRequest(sms, PHONES[0], null, DesigneeMessageText.SMS_BODY)
        for (secret in listOf(PHONES[0], emailOf(5), DesigneeMessageText.SMS_BODY)) assertFalse(printed.contains(secret))
        assertNull(MonitoringStorageUnavailable().cause)
    }

    @Test
    fun aContactChangeInvalidatesOutstandingDesigneeDeliveriesWithoutAnAttempt() {
        val plan = EventDeliveryPlan.forEvent(vital, authorized(vital, contact(1, 5)))
        val (owner, sms) = DeliveryRules.initialRecords(plan)
        assertEquals(DeliveryState.Skipped(0, SkipCode.DESIGNEE_OPTED_OUT, t + 9), DeliveryRules.invalidate(sms, SkipCode.DESIGNEE_OPTED_OUT, t + 9)!!.state)
        val held = (DeliveryRules.claim(sms, t, 60_000, RetryPolicy()) as ClaimResult.Claimed).record
        // In flight (even with a live lease): the claimed attempt counts, never before its claim time.
        assertEquals(DeliveryState.Skipped(1, SkipCode.DESIGNEE_NOT_AUTHORIZED, t), DeliveryRules.invalidate(held, SkipCode.DESIGNEE_NOT_AUTHORIZED, t - 5)!!.state)
        assertEquals(null, DeliveryRules.invalidate(owner, SkipCode.DESIGNEE_OPTED_OUT, t)) // Owner notifications untouched.
        val done = DeliveryRecord(sms.identity, DeliveryState.Completed(1, DeliveryOutcome.HandedOff, t))
        assertEquals(null, DeliveryRules.invalidate(done, SkipCode.DESIGNEE_OPTED_OUT, t)) // A completed handoff stays as it happened.
        assertThrows(IllegalArgumentException::class.java) { DeliveryRules.invalidate(sms, SkipCode.CHANNEL_UNAVAILABLE, t) }
        assertThrows(IllegalArgumentException::class.java) { DeliveryState.Skipped(0, SkipCode.NO_ADDRESS_FOR_CHANNEL, t) } // Still needs an attempt.
    }
}
