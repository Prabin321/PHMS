package com.phms.app.monitoring

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class MonitoringPrivacyAndInteractionTest {
    private val t = 1_795_000_000_000L
    private val sourceRef = InteractionSourceRef("test-only-source", "0")

    /** Placeholder names (no real medicines) that would be sensitive if they leaked. */
    private val secretNames = listOf("Secretmed Alpha", "Secretmed Beta+Gamma", "Secretmed Delta")
    private val secretWording = "SECRET source wording about Secretmed"

    private fun rejects(block: () -> Unit) {
        assertThrows(IllegalArgumentException::class.java) { block() }
    }

    /** Test-only source keyed by placeholder name pairs; encodes no real clinical data. */
    private class FakeSource(private val entries: Map<DrugNamePair, InteractionReport>) : InteractionSource {
        override val ref = InteractionSourceRef("test-only-source", "0")
        var lookups = 0
        override fun lookup(pair: DrugNamePair): InteractionReport? {
            lookups++
            return entries[pair]
        }
    }

    private fun fakeWithTwoEntries(): FakeSource {
        val ab = DrugNamePair.of(secretNames[0], secretNames[1])!!
        val ad = DrugNamePair.of(secretNames[0], secretNames[2])!!
        return FakeSource(mapOf(
            ab to InteractionReport(ab, "entry-ab", lifeThreateningPerSource = true, wording = secretWording),
            ad to InteractionReport(ad, "entry-ad", lifeThreateningPerSource = false, wording = secretWording)
        ))
    }

    private fun sampleEvents(): List<MonitoringEvent> {
        val findings = InteractionMatcher(fakeWithTwoEntries()).conflicts(
            MedicationName(MedicationId(10), secretNames[0]),
            listOf(MedicationName(MedicationId(20), secretNames[1]), MedicationName(MedicationId(30), secretNames[2]))
        )
        return listOf(
            MonitoringEvent.VitalOutOfLimit(1, 42, 0, "BLOOD_PRESSURE", -2_208_988_800_000L, t),
            MonitoringEvent.MissedDose(1, 7, t, t)
        ) + findings.map { it.toEvent(1, ConflictTrigger.AtDoseTime(9), t, t) }
    }

    @Test
    fun persistableEventsAndKeysContainNoNamesOrSourceWording() {
        val events = sampleEvents()
        assertEquals(4, events.size)
        for (event in events) {
            // Every field of the event (data-class toString lists them) and its key.
            val fields = event.toString() + " " + event.identity.key + " " + event.basis.toString()
            for (secret in secretNames + secretWording + listOf("secretmed", "182", "mmHg")) {
                assertTrue("$secret leaked into $fields", !fields.contains(secret, ignoreCase = true))
            }
        }
        val conflict = events.filterIsInstance<MonitoringEvent.MedicationConflict>().first()
        assertEquals("v1:conflict:dose:9:pair:10-20", conflict.identity.key)
        assertEquals(AlertBasis.SourceClassification(sourceRef, "entry-ab", true), conflict.classification)
        // Keys consist only of the version, structured words and decimal ids.
        assertTrue(events.all { Regex("""^v1:[a-z:-]+[0-9a-z:-]*$""").matches(it.identity.key) })
    }

    @Test
    fun redactedToStringsAndErrorsNeverIncludeNames() {
        val names = DrugNamePair.of(secretNames[0], secretNames[1])!!
        val report = InteractionReport(names, "entry-ab", true, secretWording)
        val texts = listOf(
            DrugName.of(secretNames[0]).toString(), names.toString(), report.toString(),
            MedicationName(MedicationId(10), secretNames[0]).toString()
        )
        assertTrue(texts.toString(), texts.none { it.contains("secretmed", ignoreCase = true) || it.contains("SECRET") })
        // Error messages from the matcher do not echo names.
        val wrong = object : InteractionSource {
            override val ref = InteractionSourceRef("broken", "0")
            override fun lookup(pair: DrugNamePair) = report
        }
        val error = assertThrows(IllegalArgumentException::class.java) {
            InteractionMatcher(wrong).conflicts(MedicationName(MedicationId(1), secretNames[2]), listOf(MedicationName(MedicationId(2), "Secretmed Omega")))
        }
        assertTrue(error.message.orEmpty(), !error.message.orEmpty().contains("secretmed", ignoreCase = true))
    }

    @Test
    fun notificationTextIsIdenticalAndHasNoHealthDetails() {
        val texts = sampleEvents().map { MonitoringNotificationText.forEvent(it) }.toSet()
        assertEquals(1, texts.size)
        val text = texts.single()
        assertEquals(NotificationText("monitoring_alerts", "PHMS", "You have a new PHMS alert. Sign in to view it."), text)
        val shown = (text.title + " " + text.body).lowercase()
        assertTrue(shown.none { it.isDigit() })
        val forbidden = listOf("blood", "glucose", "cholesterol", "heart", "vital", "mmhg", "bpm", "limit", "dose",
            "medicine", "medication", "missed", "conflict", "drug", "life", "threat", "designee", "secretmed")
        assertTrue(forbidden.filter { shown.contains(it) }.toString(), forbidden.none { shown.contains(it) })
    }

    @Test
    fun matcherNormalizesNamesButIdentifiesPairsByMedicationIdOnly() {
        val fake = fakeWithTwoEntries()
        val findings = InteractionMatcher(fake).conflicts(
            MedicationName(MedicationId(10), "  SECRETMED   alpha "),
            listOf(
                MedicationName(MedicationId(30), "secretmed delta"),
                MedicationName(MedicationId(20), "Secretmed BETA+gamma"),
                MedicationName(MedicationId(20), "duplicate id ignored"),
                MedicationName(MedicationId(10), "same id as candidate"),
                MedicationName(MedicationId(40), "  "),
                MedicationName(MedicationId(50), "secretmed alpha") // Same name as the candidate.
            )
        )
        assertEquals(listOf("10-20", "10-30"), findings.map { it.pair.key })
        assertEquals(listOf(true, false), findings.map { it.classification.lifeThreateningPerSource }) // Verbatim from the source.
        assertEquals(listOf("entry-ab", "entry-ad"), findings.map { it.classification.entryId })
        assertEquals(secretWording, findings.first().wording) // Display-only wording stays outside the event.
        assertEquals(2, fake.lookups)
        assertTrue(InteractionMatcher(FakeSource(emptyMap())).conflicts(
            MedicationName(MedicationId(1), secretNames[0]), listOf(MedicationName(MedicationId(2), secretNames[1]))
        ).isEmpty())
        assertEquals(DrugNamePair.of("a b", "c"), DrugNamePair.of("C", "  A   B "))
        assertNull(DrugNamePair.of("same", " SAME "))
        assertNull(DrugName.of("   "))
        rejects { InteractionReport(DrugNamePair.of("a", "b")!!, "free text id", false, null) }
    }

    @Test
    fun deliveryPlansBelongToTheirEventAndAuthorizedDesigneesOnly() {
        val event = MonitoringEvent.MissedDose(1, 7, t, t)
        val ownerOnly = EventDeliveryPlan.forEvent(event, AuthorizedDesignees.none(1))
        assertEquals(listOf(DeliveryIdentity(event.identity, DeliveryChannel.LOCAL_NOTIFICATION, Recipient.Owner)), ownerOnly.deliveries)

        val designees = authorized(event, contact(1, 8), contact(1, 5), cause = MissedDoseCause.NOT_ACKNOWLEDGED)
        val plan = EventDeliveryPlan.forEvent(event, designees)
        assertEquals(listOf("LOCAL_NOTIFICATION|owner", "DESIGNEE_SMS|contact:5", "DESIGNEE_EMAIL|contact:5",
            "DESIGNEE_SMS|contact:8", "DESIGNEE_EMAIL|contact:8"), plan.deliveries.map { it.targetKey })
        assertTrue(plan.deliveries.all { it.event == event.identity })

        rejects { EventDeliveryPlan.forEvent(event, AuthorizedDesignees.none(2)) } // Another account's designees.
        rejects { EventDeliveryPlan.forEvent(MonitoringEvent.MissedDose(2, 7, t, t), designees) }
        assertTrue(authorized(event, contact(1, 0), cause = MissedDoseCause.NOT_ACKNOWLEDGED).contactIds.isEmpty()) // Invalid id: never planned.
        rejects { AuthorizedDesignees.none(0) }
    }

    /**
     * Executable statement of the Phase 2 writer contract (test-only reference, not production):
     * owner-bound and idempotent per event identity, event and deliveries recorded together.
     */
    private class ReferenceWriter(override val ownerId: Long) : MonitoringEventWriter {
        val events = mutableMapOf<EventIdentity, MonitoringEvent>()
        val deliveries = mutableSetOf<DeliveryIdentity>()
        override suspend fun record(plan: EventDeliveryPlan): MonitoringEventWriter.RecordResult {
            require(plan.event.userId == ownerId) { "Event belongs to another account" }
            if (events.putIfAbsent(plan.event.identity, plan.event) != null) return MonitoringEventWriter.RecordResult.ALREADY_RECORDED
            deliveries += plan.deliveries
            return MonitoringEventWriter.RecordResult.RECORDED
        }
    }

    @Test
    fun writerContractIsOwnerBoundAndIdempotent() = runBlocking<Unit> {
        val writer = ReferenceWriter(ownerId = 1)
        val event = MonitoringEvent.VitalOutOfLimit(1, 42, 0, "HEART_RATE", t, t)
        val plan = EventDeliveryPlan.forEvent(event, AuthorizedDesignees.none(1))
        assertEquals(MonitoringEventWriter.RecordResult.RECORDED, writer.record(plan))
        assertEquals(MonitoringEventWriter.RecordResult.ALREADY_RECORDED, writer.record(plan))
        assertEquals(1, writer.deliveries.size)
        val other = MonitoringEvent.MissedDose(2, 7, t, t)
        assertThrows(IllegalArgumentException::class.java) {
            runBlocking { writer.record(EventDeliveryPlan.forEvent(other, AuthorizedDesignees.none(2))) }
        }
    }
}
