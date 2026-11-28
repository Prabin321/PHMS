package com.phms.app.data

import com.phms.app.monitoring.AlertBasis
import com.phms.app.monitoring.AlertPresentation
import com.phms.app.monitoring.ConflictTrigger
import com.phms.app.monitoring.DemoInteractionSource
import com.phms.app.monitoring.InteractionSourceRef
import com.phms.app.monitoring.MedicationId
import com.phms.app.monitoring.MedicationPair
import com.phms.app.monitoring.MonitoringEvent
import java.time.ZoneOffset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** MON-002 / MED-002 conflict alerts in the existing `alerts` columns: strict round trip (drug interactions, Stage 2). */
class ConflictAlertMapperTest {
    private val t = 1_795_000_000_000L

    private fun conflict(trigger: ConflictTrigger, entry: String = "pdi-1", lifeThreatening: Boolean = true, low: Long = 3, high: Long = 9) =
        MonitoringEvent.MedicationConflict(7, trigger, MedicationPair.of(MedicationId(low), MedicationId(high)),
            AlertBasis.SourceClassification(DemoInteractionSource.ref, entry, lifeThreatening), t - 5, t)

    private fun row(event: MonitoringEvent) = MonitoringRowMapper.alertEntity(event).copy(id = 1)

    @Test
    fun schedulingAndDoseTimeConflictsRoundTripWithStableIdsOnly() {
        for (event in listOf(conflict(ConflictTrigger.AtScheduling(MedicationId(9))), conflict(ConflictTrigger.AtDoseTime(40), entry = "pdi-4", lifeThreatening = false))) {
            val row = row(event)
            assertEquals(event, MonitoringRowMapper.alertRecord(row)!!.event)
            assertEquals(0L, row.sourceRevision)
            assertTrue(row.sourceCode.startsWith("phms-demo-interactions/1/pdi-"))
        }
        val scheduling = row(conflict(ConflictTrigger.AtScheduling(MedicationId(9))))
        assertEquals("v1:conflict:schedule:9:pair:3-9", scheduling.eventKey)
        assertEquals(9L, scheduling.sourceId)
        assertEquals("URGENT", scheduling.urgency)
        val dose = row(conflict(ConflictTrigger.AtDoseTime(40)))
        assertEquals("v1:conflict:dose:40:pair:3-9", dose.eventKey)
        assertEquals(40L, dose.sourceId)
        // Distinct triggers for the same pair are distinct events (separate deduplication keys).
        assertFalse(scheduling.eventKey == dose.eventKey)
        // Only ids and structured codes: no medicine name can appear anywhere in the row.
        val text = (scheduling.toString() + dose.toString()).lowercase()
        for (name in listOf("aspirin", "warfarin", "ibuprofen", "lisinopril")) assertFalse(name, text.contains(name))
    }

    @Test
    fun malformedOrUnverifiableConflictRowsAreRejected() {
        val good = row(conflict(ConflictTrigger.AtDoseTime(40)))
        val malformed = listOf(
            good.copy(sourceCode = "other-source/1/pdi-1"), // Unknown source.
            good.copy(sourceCode = "phms-demo-interactions/2/pdi-1"), // Unknown version.
            good.copy(sourceCode = "phms-demo-interactions/1/pdi-9"), // Unknown entry.
            good.copy(sourceCode = "phms-demo-interactions/1/pdi-4"), // Moderate entry with an URGENT row: classification mismatch.
            good.copy(sourceCode = "phms-demo-interactions/1"), // Not three parts.
            good.copy(sourceId = 41), // Trigger id does not match the key.
            good.copy(sourceRevision = 1),
            good.copy(urgency = "ATTENTION"), // Life-threatening entry must be URGENT.
            good.copy(eventKey = "v1:conflict:dose:40:pair:9-3"), // Pair not canonical.
            good.copy(eventKey = "v1:conflict:dose:40:pair:3-3"), // A medicine with itself.
            good.copy(eventKey = "v1:conflict:dose:040:pair:3-9"), // Not the canonical key.
            good.copy(eventKey = "v1:conflict:week:40:pair:3-9")
        )
        for (row in malformed) assertNull(row.toString(), MonitoringRowMapper.alertRecord(row))
        // A conflict from a source PHMS does not know is never persisted.
        val foreign = MonitoringEvent.MedicationConflict(7, ConflictTrigger.AtDoseTime(40), MedicationPair.of(MedicationId(3), MedicationId(9)),
            AlertBasis.SourceClassification(InteractionSourceRef("other-source", "1"), "x-1", true), t - 5, t)
        assertThrows(IllegalArgumentException::class.java) { MonitoringRowMapper.alertEntity(foreign) }
    }

    @Test
    fun theWriterRejectsWhatTheReaderWouldRejectSoNothingMalformedIsCommitted() {
        // Unknown entry under the known demo source.
        assertThrows(IllegalArgumentException::class.java) { MonitoringRowMapper.alertEntity(conflict(ConflictTrigger.AtDoseTime(40), entry = "pdi-9")) }
        // A valid entry with the wrong classification (pdi-4 is moderate; pdi-1 life-threatening).
        assertThrows(IllegalArgumentException::class.java) { MonitoringRowMapper.alertEntity(conflict(ConflictTrigger.AtDoseTime(40), entry = "pdi-4", lifeThreatening = true)) }
        assertThrows(IllegalArgumentException::class.java) { MonitoringRowMapper.alertEntity(conflict(ConflictTrigger.AtDoseTime(40), entry = "pdi-1", lifeThreatening = false)) }
        // Whatever the writer accepts, the reader decodes identically (urgency included).
        for (entry in DemoInteractionSource.entries) {
            val event = conflict(ConflictTrigger.AtScheduling(MedicationId(9)), entry = entry.entryId, lifeThreatening = entry.lifeThreatening)
            val row = row(event)
            assertEquals(if (entry.lifeThreatening) "URGENT" else "ATTENTION", row.urgency)
            assertEquals(event, MonitoringRowMapper.alertRecord(row)!!.event)
        }
    }

    @Test
    fun dosetimeRetriesBackOffBoundedly() {
        assertEquals(15 * 60_000L, DoseInteractionChecks.backoff(1))
        assertEquals(30 * 60_000L, DoseInteractionChecks.backoff(2))
        assertEquals(24 * 60 * 60_000L, DoseInteractionChecks.backoff(20))
        assertEquals(24 * 60 * 60_000L, DoseInteractionChecks.backoff(Int.MAX_VALUE)) // Never a tight loop, never overflow.
    }

    @Test
    fun theAlertsScreenNamesTheDemonstrationSourceAndNoMedicine() {
        val item = AlertPresentation.item(MonitoringRowMapper.alertRecord(row(conflict(ConflictTrigger.AtDoseTime(40))))!!, ZoneOffset.UTC)
        assertEquals("Medication conflict", item.title)
        assertTrue(item.reason.contains("PHMS demo interactions v1 (demonstration data, not a medical reference)"))
        assertTrue(item.reason.contains("at a scheduled dose time"))
        assertTrue(item.reason.endsWith("The source classifies it as life-threatening."))
        assertTrue(item.urgent)
        val atScheduling = AlertPresentation.item(MonitoringRowMapper.alertRecord(row(conflict(ConflictTrigger.AtScheduling(MedicationId(9)))))!!, ZoneOffset.UTC)
        assertTrue(atScheduling.reason.contains("when a medicine was scheduled"))
    }
}
