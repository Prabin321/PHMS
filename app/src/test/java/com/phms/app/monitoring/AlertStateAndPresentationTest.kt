package com.phms.app.monitoring

import java.time.ZoneOffset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class AlertStateAndPresentationTest {
    private val t = 1_795_000_000_000L
    private val utc = ZoneOffset.UTC

    private fun rejects(block: () -> Unit) {
        assertThrows(IllegalArgumentException::class.java) { block() }
    }

    private fun vital(alertId: Long, owner: Long, detectedAt: Long, occurredAt: Long = detectedAt - 1_000, type: String = "HEART_RATE") =
        AlertRecord(alertId, MonitoringEvent.VitalOutOfLimit(owner, alertId, 0, type, occurredAt, detectedAt))

    @Test
    fun listIsOwnerScopedAndNewestFirstWithStableTies() {
        val records = listOf(
            vital(1, owner = 1, detectedAt = t),
            vital(2, owner = 2, detectedAt = t + 50), // Another account.
            vital(3, owner = 1, detectedAt = t + 10),
            vital(4, owner = 1, detectedAt = t + 10, occurredAt = t + 5), // Same detection time, later occurrence.
            vital(5, owner = 1, detectedAt = t + 10, occurredAt = t + 5), // Full tie: higher id first.
            AlertRecord(6, MonitoringEvent.MissedDose(1, 7, t, t + 20), AlertReadState.Dismissed(t + 21, t + 21))
        )
        assertEquals(listOf(5L, 4L, 3L, 1L), AlertListRules.forOwner(1, records).map { it.alertId })
        assertEquals(listOf(6L, 5L, 4L, 3L, 1L), AlertListRules.forOwner(1, records, includeDismissed = true).map { it.alertId })
        assertEquals(listOf(2L), AlertListRules.forOwner(2, records).map { it.alertId })
        assertTrue(AlertListRules.forOwner(3, records).isEmpty())
        assertEquals(4, AlertListRules.unreadCount(1, records))
        assertEquals(listOf(5L, 4L, 3L, 1L), AlertListRules.forOwner(1, records.reversed()).map { it.alertId }) // Input order irrelevant.
        rejects { AlertListRules.forOwner(0, records) }
    }

    @Test
    fun seenAndDismissedTransitionsAreOneWayAndIdempotent() {
        val unread = vital(1, owner = 1, detectedAt = t)
        val seen = AlertReadRules.markSeen(unread, 1, t + 5) as ReadTransition.Changed
        assertEquals(AlertReadState.Seen(t + 5), seen.record.readState)
        val seenAgain = AlertReadRules.markSeen(seen.record, 1, t + 9)
        assertTrue(seenAgain is ReadTransition.Unchanged)
        assertEquals(AlertReadState.Seen(t + 5), seenAgain.record.readState) // First seen time kept.

        val dismissed = AlertReadRules.dismiss(seen.record, 1, t + 7) as ReadTransition.Changed
        assertEquals(AlertReadState.Dismissed(t + 5, t + 7), dismissed.record.readState)
        assertTrue(AlertReadRules.dismiss(dismissed.record, 1, t + 8) is ReadTransition.Unchanged)
        assertTrue(AlertReadRules.markSeen(dismissed.record, 1, t + 8) is ReadTransition.Unchanged) // No way back.

        val dismissedDirectly = AlertReadRules.dismiss(unread, 1, t + 3) as ReadTransition.Changed
        assertEquals(AlertReadState.Dismissed(t + 3, t + 3), dismissedDirectly.record.readState) // Dismiss implies seen.
    }

    @Test
    fun invalidReadAccessAndStatesAreRejected() {
        val unread = vital(1, owner = 1, detectedAt = t)
        val dismissed = (AlertReadRules.dismiss(unread, 1, t + 3) as ReadTransition.Changed).record
        // Another account is rejected always, including for replays that would change nothing.
        rejects { AlertReadRules.markSeen(unread, ownerId = 2, nowMillis = t + 1) }
        rejects { AlertReadRules.dismiss(unread, ownerId = 2, nowMillis = t + 1) }
        rejects { AlertReadRules.dismiss(dismissed, ownerId = 2, nowMillis = t + 9) }
        rejects { AlertReadRules.markSeen(dismissed, ownerId = 0, nowMillis = t + 9) }
        // A real change needs a valid time.
        rejects { AlertReadRules.markSeen(unread, 1, 0) }
        rejects { AlertReadRules.dismiss(unread, 1, -5) }
        rejects { AlertReadState.Seen(0) }
        rejects { AlertReadState.Dismissed(t + 5, t + 4) }
        rejects { AlertRecord(0, unread.event) }
        rejects { AlertRecord(1, unread.event, AlertReadState.Seen(t - 1)) }
    }

    @Test
    fun repeatedTransitionsAfterClockRollbackAreUnchanged() {
        val unread = vital(1, owner = 1, detectedAt = t)
        val dismissed = (AlertReadRules.dismiss(unread, 1, t + 100) as ReadTransition.Changed).record
        // The wall clock moves back before the detection time: replays still succeed, unchanged.
        assertEquals(ReadTransition.Unchanged(dismissed), AlertReadRules.dismiss(dismissed, 1, t - 5_000))
        assertEquals(ReadTransition.Unchanged(dismissed), AlertReadRules.dismiss(dismissed, 1, -1)) // Even an invalid time.
        // A stale mark-seen cannot revert a dismissal.
        assertEquals(ReadTransition.Unchanged(dismissed), AlertReadRules.markSeen(dismissed, 1, t - 5_000))
        val seen = (AlertReadRules.markSeen(unread, 1, t + 50) as ReadTransition.Changed).record
        assertEquals(ReadTransition.Unchanged(seen), AlertReadRules.markSeen(seen, 1, t - 5_000))
    }

    @Test
    fun realTransitionsAfterClockRollbackStayMonotonic() {
        val unread = vital(1, owner = 1, detectedAt = t)
        // Seen with a clock earlier than detection: recorded at the detection time.
        assertEquals(AlertReadState.Seen(t), (AlertReadRules.markSeen(unread, 1, t - 5_000) as ReadTransition.Changed).record.readState)
        assertEquals(AlertReadState.Dismissed(t, t), (AlertReadRules.dismiss(unread, 1, t - 5_000) as ReadTransition.Changed).record.readState)
        // Dismissed with a clock earlier than the seen time: dismissal recorded at the seen time.
        val seen = (AlertReadRules.markSeen(unread, 1, t + 500) as ReadTransition.Changed).record
        assertEquals(AlertReadState.Dismissed(t + 500, t + 500), (AlertReadRules.dismiss(seen, 1, t + 10) as ReadTransition.Changed).record.readState)
        assertEquals(AlertReadState.Dismissed(t + 500, t + 900), (AlertReadRules.dismiss(seen, 1, t + 900) as ReadTransition.Changed).record.readState)
    }

    @Test
    fun presentationExplainsTheReasonWithoutHealthDetails() {
        val bp = AlertRecord(1, MonitoringEvent.VitalOutOfLimit(1, 42, 0, "BLOOD_PRESSURE", 0L, t))
        val item = AlertPresentation.item(bp, utc)
        assertEquals("Vital sign outside your limits", item.title)
        assertEquals("A Blood pressure reading was outside your limits.", item.reason)
        assertEquals("Reading time: 1970-01-01 00:00", item.timeText) // Epoch-zero reading is valid.
        assertTrue(item.unread && !item.dismissed && !item.urgent)
        assertEquals("Unread alert. Vital sign outside your limits. A Blood pressure reading was outside your limits. Reading time: 1970-01-01 00:00",
            item.contentDescription)

        val historical = AlertPresentation.item(AlertRecord(2, MonitoringEvent.VitalOutOfLimit(1, 43, 0, "GLUCOSE", -2_208_988_800_000L, t)), utc)
        assertEquals("Reading time: 1900-01-01 00:00", historical.timeText)

        val missed = AlertPresentation.item(AlertRecord(3, MonitoringEvent.MissedDose(1, 7, t, t), AlertReadState.Seen(t)), utc)
        assertEquals("Missed dose", missed.title)
        assertEquals("Seen", missed.stateDescription)

        val source = InteractionSourceRef("test-source", "1")
        val conflict = MonitoringEvent.MedicationConflict(1, ConflictTrigger.AtDoseTime(9), MedicationPair.of(MedicationId(3), MedicationId(5)),
            AlertBasis.SourceClassification(source, "entry-1", lifeThreateningPerSource = true), t, t)
        val conflictItem = AlertPresentation.item(AlertRecord(4, conflict, AlertReadState.Dismissed(t, t)), utc)
        assertTrue(conflictItem.urgent)
        assertEquals("Dismissed", conflictItem.stateDescription)
        assertTrue(conflictItem.reason.endsWith("The source classifies it as life-threatening."))

        // No values, units, limits, ids, source ids or medicine details in anything shown.
        for (shown in listOf(item, historical, missed, conflictItem)) {
            val text = listOf(shown.title, shown.reason, shown.timeText, shown.contentDescription).joinToString(" ")
            for (secret in listOf("mmHg", "mg/dL", "bpm", "test-source", "entry-1", "3-5", "42", "pair", "limit:")) {
                assertFalse("$secret in $text", text.contains(secret))
            }
        }
    }

    @Test
    fun presentedListFollowsOwnerAndOrderRules() {
        val records = listOf(vital(1, 1, t), vital(2, 2, t + 5), vital(3, 1, t + 9))
        assertEquals(listOf(3L, 1L), AlertPresentation.list(1, records, utc).map { it.alertId })
        assertEquals(listOf(2L), AlertPresentation.list(2, records, utc).map { it.alertId })
        val unknownType = AlertRecord(9, MonitoringEvent.VitalOutOfLimit(1, 9, 0, "LEGACY_TYPE", t, t))
        assertEquals("A Vital sign reading was outside your limits.", AlertPresentation.item(unknownType, utc).reason)
    }
}
