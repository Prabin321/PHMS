package com.phms.app.monitoring

import com.phms.app.vitals.VitalOutOfLimitEvent
import com.phms.app.vitals.VitalType
import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

class MonitoringEventsTest {
    private val now = 1_795_000_000_000L
    private val source = InteractionSourceRef("test-source", "1")
    private val classification = AlertBasis.SourceClassification(source, "entry-1", lifeThreateningPerSource = false)

    private fun med(id: Long) = MedicationId(id)
    private fun pair(a: Long, b: Long) = MedicationPair.of(med(a), med(b))

    private fun rejects(block: () -> Unit) {
        assertThrows(IllegalArgumentException::class.java) { block() }
    }

    @Test
    fun eventKeysAreStableVersionedAndDeterministic() {
        assertEquals("v1:vital:42:r0", EventKeys.vitalOutOfLimit(42, 0))
        assertEquals("v1:missed-dose:7", EventKeys.missedDose(7))
        assertEquals("v1:conflict:dose:9:pair:3-5", EventKeys.conflict(ConflictTrigger.AtDoseTime(9), pair(5, 3)))
        assertEquals("v1:conflict:schedule:5:pair:3-5", EventKeys.conflict(ConflictTrigger.AtScheduling(med(5)), pair(3, 5)))
        // Same ids, same identity; times are not part of identity.
        assertEquals(
            MonitoringEvent.VitalOutOfLimit(1, 42, 5, "HEART_RATE", now, now).identity,
            MonitoringEvent.VitalOutOfLimit(1, 42, 5, "HEART_RATE", now - 99, now + 99).identity
        )
    }

    @Test
    fun eachRevisionOfAReadingIsADifferentEvent() {
        val ids = listOf(0L, now + 1, now + 2).map { MonitoringEvent.VitalOutOfLimit(1, 42, it, "GLUCOSE", now, now).identity }
        assertEquals(3, ids.toSet().size)
        assertNotEquals(MonitoringEvent.VitalOutOfLimit(1, 43, 0, "GLUCOSE", now, now).identity, ids.first())
    }

    @Test
    fun medicationPairsAreCanonicalAndUnambiguous() {
        assertEquals(pair(3, 5), pair(5, 3)) // Reversed pair.
        assertEquals("3-5", pair(5, 3).key)
        // Distinct pairs never share a key, including ones whose digits could run together.
        val pairs = listOf(pair(1, 23), pair(12, 3), pair(1, 2), pair(2, 3), pair(1, 3), pair(11, 2), pair(1, 12))
        assertEquals(pairs.size, pairs.map { it.key }.toSet().size)
        // The old name-joined collision ("a"+"b+c" vs "a+b"+"c") cannot happen: keys hold only ids.
        val trigger = ConflictTrigger.AtDoseTime(9)
        assertNotEquals(EventKeys.conflict(trigger, pair(1, 23)), EventKeys.conflict(trigger, pair(12, 3)))
        assertEquals(Regex("""^v1:conflict:dose:9:pair:\d+-\d+$""").matches(EventKeys.conflict(trigger, pair(12, 3))), true)
    }

    @Test
    fun conflictIdentitySeparatesTriggerPairAndOwner() {
        fun conflict(owner: Long, trigger: ConflictTrigger, p: MedicationPair) =
            MonitoringEvent.MedicationConflict(owner, trigger, p, classification, now, now).identity
        val base = conflict(1, ConflictTrigger.AtDoseTime(9), pair(3, 5))
        assertEquals(base, conflict(1, ConflictTrigger.AtDoseTime(9), pair(5, 3)))
        val all = setOf(
            base,
            conflict(1, ConflictTrigger.AtDoseTime(10), pair(3, 5)), // Different dose.
            conflict(1, ConflictTrigger.AtScheduling(med(9)), pair(3, 5)), // Scheduling, same number.
            conflict(1, ConflictTrigger.AtDoseTime(9), pair(3, 6)), // Different pair.
            conflict(2, ConflictTrigger.AtDoseTime(9), pair(3, 5)) // Different owner.
        )
        assertEquals(5, all.size)
    }

    @Test
    fun identityIsSeparatedByAccount() {
        val alice = MonitoringEvent.MissedDose(1, 7, now, now).identity
        val bob = MonitoringEvent.MissedDose(2, 7, now, now).identity
        assertEquals(alice.key, bob.key)
        assertNotEquals(alice, bob)
    }

    @Test
    fun urgencyFollowsOnlyTheSourceClassification() {
        val vital = MonitoringEvent.VitalOutOfLimit(1, 42, 0, "HEART_RATE", now, now)
        assertEquals(AlertBasis.ConfiguredLimitExceeded, vital.basis)
        assertEquals(AlertUrgency.ATTENTION, vital.urgency)
        assertEquals(AlertBasis.DoseRecordedMissed, MonitoringEvent.MissedDose(1, 7, now, now).basis)
        val notFlagged = MonitoringEvent.MedicationConflict(1, ConflictTrigger.AtDoseTime(9), pair(3, 5), classification, now, now)
        val flagged = notFlagged.copy(classification = classification.copy(lifeThreateningPerSource = true))
        assertEquals(AlertUrgency.ATTENTION, notFlagged.urgency)
        assertEquals(AlertUrgency.URGENT, flagged.urgency)
        assertEquals(source, (flagged.basis as AlertBasis.SourceClassification).source)
        for (type in AlertType.entries) assertEquals(type, AlertType.fromCode(type.code))
        assertNull(AlertType.fromCode("OTHER"))
    }

    private fun handoff(recordedAt: Long, userId: Long = 3, readingId: Long = 11, revision: Long = 0) = VitalOutOfLimitEvent(
        userId = userId, readingId = readingId, revision = revision, type = VitalType.BLOOD_PRESSURE,
        value1 = 182.0, value2 = 95.0, unit = "mmHg", recordedAt = recordedAt, limits = VitalType.BLOOD_PRESSURE.defaultLimits
    )

    @Test
    fun vitalAdapterAcceptsHistoricalZeroAndPositiveReadingTimes() {
        val year1900 = Instant.parse("1900-01-01T00:00:00Z").toEpochMilli() // Negative epoch milliseconds.
        for (recordedAt in listOf(year1900, -1L, 0L, 1L, now)) {
            val event = MonitoringEvent.VitalOutOfLimit.from(handoff(recordedAt), detectedAt = now)
            assertEquals(recordedAt, event.occurredAt) // Measurement time kept exactly.
            assertEquals(now, event.detectedAt) // Creation time kept separately.
            assertEquals(EventIdentity(3, "v1:vital:11:r0"), event.identity)
        }
        // The adapter drops values, unit and limits: the event equals one built from ids and times only.
        assertEquals(MonitoringEvent.VitalOutOfLimit(3, 11, 0, "BLOOD_PRESSURE", 0L, now), MonitoringEvent.VitalOutOfLimit.from(handoff(0L), now))
    }

    @Test
    fun vitalAdapterRejectsInvalidOwnerReadingRevisionAndDetectionTime() {
        rejects { MonitoringEvent.VitalOutOfLimit.from(handoff(now, userId = 0), now) }
        rejects { MonitoringEvent.VitalOutOfLimit.from(handoff(now, readingId = 0), now) }
        rejects { MonitoringEvent.VitalOutOfLimit.from(handoff(now, readingId = -4), now) }
        rejects { MonitoringEvent.VitalOutOfLimit.from(handoff(now, revision = -1), now) }
        rejects { MonitoringEvent.VitalOutOfLimit.from(handoff(now), detectedAt = 0) }
        rejects { MonitoringEvent.VitalOutOfLimit.from(handoff(now), detectedAt = -1) }
    }

    @Test
    fun invalidEventInputsAreRejected() {
        rejects { MonitoringEvent.VitalOutOfLimit(1, 42, 0, "Heart rate!", now, now) } // Not a bounded token.
        rejects { MonitoringEvent.MissedDose(-1, 7, now, now) }
        rejects { MonitoringEvent.MissedDose(1, 0, now, now) }
        rejects { MonitoringEvent.MissedDose(1, 7, now, 0) }
        rejects { MonitoringEvent.MedicationConflict(0, ConflictTrigger.AtDoseTime(9), pair(3, 5), classification, now, now) }
        rejects { ConflictTrigger.AtDoseTime(0) }
        rejects { MedicationId(0) }
        rejects { MedicationId(-7) }
        rejects { pair(4, 4) } // A medication cannot conflict with itself.
        rejects { EventIdentity(0, "v1:missed-dose:7") }
        rejects { EventIdentity(1, " ") }
        rejects { InteractionSourceRef("", "1") }
        rejects { InteractionSourceRef("source with spaces", "1") }
        rejects { InteractionSourceRef("source", "x".repeat(65)) }
        rejects { AlertBasis.SourceClassification(source, "free text entry", false) }
        // Dose and scheduling times may be historical or zero; only detection time is constrained.
        assertEquals(-5L, MonitoringEvent.MissedDose(1, 7, -5, now).occurredAt)
    }
}
