package com.phms.app.monitoring

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Codex Stage 2 review, HIGH 1: an unavailable comparison always wins, and partial findings are kept. */
class InteractionPrecedenceTest {
    /** The demo source, except that comparisons involving [offline] cannot be answered. */
    private class PartlyUnavailable(private val offline: String) : InteractionSource {
        override val ref = DemoInteractionSource.ref
        override fun lookup(pair: DrugNamePair) = (check(pair) as? InteractionLookup.Listed)?.report
        override fun check(pair: DrugNamePair): InteractionLookup =
            if (DrugName.of(offline) in setOf(pair.first, pair.second)) InteractionLookup.Unavailable else DemoInteractionSource.check(pair)
    }

    private fun med(id: Long, name: String) = MedicationName(MedicationId(id), name)

    private fun check(candidate: String, offline: String, vararg others: Pair<Long, String>) =
        InteractionMatcher(PartlyUnavailable(offline)).check(med(99, candidate), others.map { med(it.first, it.second) })

    @Test
    fun unavailableTakesPrecedenceOverEveryOtherResultButKeepsTheFindings() {
        val lifeThreatening = check("Aspirin", "Ibuprofen", 1L to "Warfarin", 2L to "Ibuprofen")
        assertEquals(InteractionCheck.Outcome.UNAVAILABLE, lifeThreatening.outcome)
        assertEquals(listOf("1-99"), lifeThreatening.findings.map { it.pair.key }) // Still shown.
        assertEquals(listOf(2L), lifeThreatening.unavailable.map { it.value })

        val moderate = check("Lisinopril", "Aspirin", 1L to "Ibuprofen", 2L to "Aspirin")
        assertEquals(InteractionCheck.Outcome.UNAVAILABLE, moderate.outcome)
        assertEquals(1, moderate.findings.size)

        val unknown = check("Demo Medicine", "Warfarin", 1L to "Warfarin")
        assertEquals(InteractionCheck.Outcome.UNAVAILABLE, unknown.outcome) // Unavailable beats unknown too.
        val unknownAndOffline = check("Aspirin", "Warfarin", 1L to "Demo Medicine", 2L to "Warfarin")
        assertEquals(listOf(1L), unknownAndOffline.unknown.map { it.value })
        assertEquals(InteractionCheck.Outcome.UNAVAILABLE, unknownAndOffline.outcome)

        val offline = InteractionMatcher(UnavailableInteractionSource(InteractionSourceRef("future-source", "1")))
            .check(med(99, "Aspirin"), listOf(med(1, "Warfarin"), med(2, "Ibuprofen")))
        assertEquals(InteractionCheck.Outcome.UNAVAILABLE, offline.outcome)
        assertTrue(offline.findings.isEmpty())
    }

    @Test
    fun theFullPrecedenceOrderIsExplicit() {
        assertEquals(
            listOf("UNAVAILABLE", "LIFE_THREATENING_LISTED", "LISTED", "INCOMPLETE", "NONE_LISTED"),
            InteractionCheck.Outcome.entries.map { it.name }
        )
    }
}
