package com.phms.app.monitoring

import java.time.ZoneOffset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Designee Stage 4: the Alerts screen's handoff rows and result messages are truthful (pure). */
class DesigneeHandoffPresentationTest {
    private val t = 1_795_000_000_000L
    private val event = MonitoringEvent.VitalOutOfLimit(1, 42, 0, "HEART_RATE", t - 1_000, t)
    private val alert = AlertRecord(9, event)
    private val sms = DeliveryIdentity(event.identity, DeliveryChannel.DESIGNEE_SMS, Recipient.Designee(5))
    private val email = DeliveryIdentity(event.identity, DeliveryChannel.DESIGNEE_EMAIL, Recipient.Designee(5))

    private fun item(state: DeliveryState, identity: DeliveryIdentity = sms, name: String? = "Demo Contact", now: Long = t + 1, record: AlertRecord = alert) =
        DesigneeHandoffPresentation.item(3, DeliveryRecord(identity, state), record, name, now, ZoneOffset.UTC)

    /** Removes the one allowed phrase, then checks no success claim remains. */
    private fun claimsDelivery(text: String) = text.replace("PHMS cannot confirm it was sent.", "").lowercase().let { rest ->
        Regex("""\b(sent|delivered|received|successful(ly)?)\b""").containsMatchIn(rest) // Whole words ("consent" is fine).
    }

    @Test
    fun onlyAPendingFreshHandoffToAnExistingContactCanBeOpened() {
        val pending = item(DeliveryState.Pending(0, t))
        assertEquals("Text message to Demo Contact", pending.title)
        assertEquals("Open messaging app", pending.action)
        assertEquals("Vital sign outside your limits", pending.alertTitle)
        assertEquals("Open email app", item(DeliveryState.Pending(0, t), email).action)
        assertNull(item(DeliveryState.Pending(0, t), name = null).action) // Contact deleted.
        assertEquals("Email to a removed contact", item(DeliveryState.Pending(0, t), email, name = null).title)
        val stale = item(DeliveryState.Pending(0, t), now = t + DesigneeHandoffExpiry.MAX_AGE_MILLIS)
        assertNull(stale.action)
        assertTrue(stale.status.contains("more than 24 hours old"))
        assertNull(item(DeliveryState.InFlight(1, t, t + 60_000)).action)
    }

    @Test
    fun finishedStatesAreDescribedTruthfully() {
        val opened = item(DeliveryState.Completed(1, DeliveryOutcome.HandedOff, t))
        assertEquals("Opened your messaging app with the prepared message. PHMS cannot confirm it was sent.", opened.status)
        assertNull(opened.action)
        assertTrue(item(DeliveryState.Skipped(0, SkipCode.DESIGNEE_OPTED_OUT, t)).status.contains("consent or details changed"))
        assertTrue(item(DeliveryState.Skipped(0, SkipCode.DESIGNEE_NOT_AUTHORIZED, t)).status.contains("removed"))
        assertTrue(item(DeliveryState.Skipped(1, SkipCode.NO_ADDRESS_FOR_CHANNEL, t)).status.contains("no valid phone number"))
        assertTrue(item(DeliveryState.Skipped(0, SkipCode.EXPIRED, t)).status.contains("24 hours"))
        assertTrue(item(DeliveryState.Exhausted(3, t)).status.contains("interrupted"))
        val states = listOf(DeliveryState.Pending(0, t), DeliveryState.InFlight(1, t, t + 1), DeliveryState.Completed(1, DeliveryOutcome.HandedOff, t),
            DeliveryState.Skipped(0, SkipCode.DESIGNEE_OPTED_OUT, t), DeliveryState.Skipped(0, SkipCode.EXPIRED, t), DeliveryState.Exhausted(3, t))
        for (state in states) assertFalse(state.toString(), claimsDelivery(item(state).status))
        // A dismissed alert's rows are marked so the screen can hide finished ones.
        assertTrue(item(DeliveryState.Pending(0, t), record = AlertRecord(9, event, AlertReadState.Dismissed(t + 1, t + 2))).alertDismissed)
    }

    @Test
    fun resultMessagesNeverClaimSendingOrDelivery() {
        val results = listOf(HandoffResult.ComposerOpened, HandoffResult.ComposerOpenedNotRecorded, HandoffResult.NoCompatibleApp,
            HandoffResult.NotAuthorized(SkipCode.DESIGNEE_OPTED_OUT), HandoffResult.NotAuthorized(SkipCode.DESIGNEE_NOT_AUTHORIZED),
            HandoffResult.InvalidDestination, HandoffResult.NotStarted, HandoffResult.StorageFailure) +
            UnavailableReason.entries.map { HandoffResult.Unavailable(it) }
        for (result in results) for (channel in listOf(DeliveryChannel.DESIGNEE_SMS, DeliveryChannel.DESIGNEE_EMAIL)) {
            val text = DesigneeHandoffPresentation.message(result, channel)
            assertFalse("$result: $text", claimsDelivery(text))
        }
        assertEquals("No email app is installed on this device. Nothing was opened.",
            DesigneeHandoffPresentation.message(HandoffResult.NoCompatibleApp, DeliveryChannel.DESIGNEE_EMAIL))
        assertTrue(HANDOFFS_NOTE.contains("never sends messages itself") && HANDOFFS_NOTE.contains("cannot confirm"))
        // The rows name no destination: only the contact's display name and the alert's generic title.
        val text = item(DeliveryState.Pending(0, t)).toString()
        for (secret in listOf("+1", "@", "142", "bpm")) assertFalse(secret, text.contains(secret))
    }

    @Test
    fun anInterruptedHandoffIsRetryableOnlyAfterItsLeaseAndWithinTheWindow() {
        val claimed = DeliveryState.InFlight(1, t, t + 60_000)
        val live = item(claimed, now = t + 59_999)
        assertNull(live.action) // A live claim: never offered twice.
        assertEquals("Opening… Please wait.", live.status)
        val interrupted = item(claimed, now = t + 60_000)
        assertEquals("Open messaging app", interrupted.action) // Lease over without a result: retryable.
        assertTrue(interrupted.status.contains("interrupted") && interrupted.status.contains("Nothing is recorded as opened"))
        assertFalse(claimsDelivery(interrupted.status)) // Lease expiry is never success.
        assertNull(item(claimed, now = t + DesigneeHandoffExpiry.MAX_AGE_MILLIS).action) // Past 24 hours.
        assertNull(item(claimed, name = null, now = t + 60_000).action) // Contact removed.
        // When time alone changes the row: the lease end, then the 24-hour window.
        assertEquals(t + 60_000, DesigneeHandoffPresentation.nextChangeAt(DeliveryRecord(sms, claimed), alert, t + 1))
        assertEquals(t + DesigneeHandoffExpiry.MAX_AGE_MILLIS, DesigneeHandoffPresentation.nextChangeAt(DeliveryRecord(sms, claimed), alert, t + 60_000))
        assertEquals(t + DesigneeHandoffExpiry.MAX_AGE_MILLIS, DesigneeHandoffPresentation.nextChangeAt(DeliveryRecord(sms, DeliveryState.Pending(0, t)), alert, t + 1))
        assertNull(DesigneeHandoffPresentation.nextChangeAt(DeliveryRecord(sms, DeliveryState.Completed(1, DeliveryOutcome.HandedOff, t)), alert, t + 1))
        assertNull(DesigneeHandoffPresentation.nextChangeAt(DeliveryRecord(sms, DeliveryState.Pending(0, t)), alert, t + DesigneeHandoffExpiry.MAX_AGE_MILLIS))
    }
}
