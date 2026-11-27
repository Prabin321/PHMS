package com.phms.app.monitoring

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** PHMS demo interactions v1 and the explicit lookup results (drug interactions, Stage 1). */
class DemoInteractionSourceTest {
    private val source = DemoInteractionSource

    private fun pair(a: String, b: String) = checkNotNull(DrugNamePair.of(a, b))

    @Test
    fun theSourceIsIdentifiedAsTheDemoFixtureWithTheFourContractEntries() {
        assertEquals(InteractionSourceRef("phms-demo-interactions", "1"), source.ref)
        assertEquals("PHMS demo interactions v1", DemoInteractionSource.DISPLAY_NAME)
        assertEquals(listOf("pdi-1", "pdi-2", "pdi-3", "pdi-4"), source.entries.map { it.entryId }) // Stable, opaque.
        assertEquals(listOf(true, true, true, false), source.entries.map { it.lifeThreatening })
        assertEquals(setOf("aspirin", "clarithromycin", "ibuprofen", "lisinopril", "nitroglycerin", "sildenafil", "simvastatin", "warfarin"),
            source.vocabulary.map { it.normalized }.toSet())
    }

    @Test
    fun everyDemoPairIsListedInBothOrdersWithItsStableIdAndClassification() {
        val expected = mapOf(
            ("aspirin" to "warfarin") to ("pdi-1" to true),
            ("nitroglycerin" to "sildenafil") to ("pdi-2" to true),
            ("clarithromycin" to "simvastatin") to ("pdi-3" to true),
            ("ibuprofen" to "lisinopril") to ("pdi-4" to false)
        )
        for ((names, entry) in expected) {
            for ((a, b) in listOf(names, names.second to names.first)) {
                val listed = source.check(pair(a, b)) as InteractionLookup.Listed
                assertEquals(entry.first, listed.report.entryId)
                assertEquals(entry.second, listed.report.lifeThreateningPerSource)
                assertEquals(entry.first, source.lookup(pair(a, b))!!.entryId) // lookup() agrees with check().
                assertTrue(listed.report.wording!!.contains(DemoInteractionSource.DISPLAY_NAME))
                assertTrue(listed.report.wording!!.contains("Not a medical reference"))
            }
        }
    }

    @Test
    fun namesAreNormalizedForCaseAndWhitespace() {
        assertTrue(source.check(pair("  ASPIRIN ", "Warfarin")) is InteractionLookup.Listed)
        assertTrue(source.check(pair("Nitro\tglycerin", "sildenafil")) is InteractionLookup.UnknownMedication) // Not a rename.
        assertTrue(source.check(pair("Clarithromycin", "SIMVASTATIN")) is InteractionLookup.Listed)
    }

    @Test
    fun knownButUnlistedUnknownAndUnavailableAreDistinctAndNeverSafe() {
        assertEquals(InteractionLookup.NotListed, source.check(pair("aspirin", "ibuprofen"))) // Both known, no entry.
        assertNull(source.lookup(pair("aspirin", "ibuprofen")))
        assertEquals(InteractionLookup.UnknownMedication, source.check(pair("aspirin", "Demo Medicine A"))) // Not in the vocabulary.
        assertEquals(InteractionLookup.UnknownMedication, source.check(pair("Demo X", "Demo Y")))
        val offline = UnavailableInteractionSource(InteractionSourceRef("future-source", "1"))
        assertEquals(InteractionLookup.Unavailable, offline.check(pair("aspirin", "warfarin")))
        assertNull(offline.lookup(pair("aspirin", "warfarin")))
    }

    private fun med(id: Long, name: String) = MedicationName(MedicationId(id), name)

    @Test
    fun theMatcherReportsWhatWasAndWasNotCheckedInADeterministicOrder() {
        val matcher = InteractionMatcher(source)
        val check = matcher.check(med(7, "Aspirin"), listOf(
            med(9, "warfarin"), med(3, "Ibuprofen"), med(5, "Demo Medicine (fictional)"), med(2, "aspirin"),
            med(4, " "), med(9, "warfarin"), med(7, "Aspirin")
        ))
        assertEquals(listOf("7-9"), check.findings.map { it.pair.key }) // Own id and repeated ids ignored.
        assertEquals(listOf(3L), check.notListed.map { it.value })
        assertEquals(listOf(4L, 5L), check.unknown.map { it.value }) // Blank and unknown names: not checked.
        assertEquals(listOf(2L), check.sameName.map { it.value }) // Same medicine in another series: not an interaction pair.
        assertEquals(InteractionCheck.Outcome.LIFE_THREATENING_LISTED, check.outcome)
        val classification = check.findings.single().classification
        assertEquals(AlertBasis.SourceClassification(source.ref, "pdi-1", true), classification)

        val several = matcher.check(med(1, "lisinopril"), listOf(med(8, "ibuprofen"), med(6, "ibuprofen")))
        assertEquals(listOf("1-6", "1-8"), several.findings.map { it.pair.key }) // Sorted numerically.
        assertEquals(InteractionCheck.Outcome.LISTED, several.outcome) // Moderate only.
    }

    @Test
    fun outcomesNeverTurnAnIncompleteOrUnavailableCheckIntoNoneListed() {
        val matcher = InteractionMatcher(source)
        assertEquals(InteractionCheck.Outcome.NONE_LISTED, matcher.check(med(1, "aspirin"), listOf(med(2, "ibuprofen"))).outcome)
        assertEquals(InteractionCheck.Outcome.NONE_LISTED, matcher.check(med(1, "aspirin"), emptyList()).outcome) // Nothing to compare.
        assertEquals(InteractionCheck.Outcome.INCOMPLETE, matcher.check(med(1, "aspirin"), listOf(med(2, "ibuprofen"), med(3, "Demo Med"))).outcome)
        val offline = InteractionMatcher(UnavailableInteractionSource(InteractionSourceRef("future-source", "1")))
        val unavailable = offline.check(med(1, "aspirin"), listOf(med(2, "warfarin")))
        assertEquals(InteractionCheck.Outcome.UNAVAILABLE, unavailable.outcome)
        assertEquals(listOf(2L), unavailable.unavailable.map { it.value })
        assertTrue(unavailable.findings.isEmpty())
        assertTrue(offline.conflicts(med(1, "aspirin"), listOf(med(2, "warfarin"))).isEmpty()) // Why callers must use check().
    }

    @Test
    fun eventIdentitiesAndLogsCarryIdsAndCodesButNeverMedicineNames() {
        val check = InteractionMatcher(source).check(med(12, "Sildenafil"), listOf(med(5, "Nitroglycerin")))
        val finding = check.findings.single()
        val atScheduling = finding.toEvent(userId = 3, trigger = ConflictTrigger.AtScheduling(MedicationId(12)), occurredAt = 1, detectedAt = 2)
        val atDose = finding.toEvent(userId = 3, trigger = ConflictTrigger.AtDoseTime(40), occurredAt = 1, detectedAt = 2)
        assertEquals("v1:conflict:schedule:12:pair:5-12", atScheduling.identity.key)
        assertEquals("v1:conflict:dose:40:pair:5-12", atDose.identity.key)
        assertEquals(AlertUrgency.URGENT, atScheduling.urgency)
        val texts = listOf(check.toString(), finding.toString(), atScheduling.toString(), atDose.identity.toString(),
            source.toString(), source.entries.joinToString(), (source.check(pair("sildenafil", "nitroglycerin")) as InteractionLookup.Listed).report.toString())
            .joinToString(" ").lowercase()
        for (name in listOf("sildenafil", "nitroglycerin", "aspirin", "warfarin")) assertFalse(name, texts.contains(name))
    }
}
