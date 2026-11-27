package com.phms.app.data

import com.phms.app.monitoring.DemoInteractionSource
import com.phms.app.monitoring.InteractionCheck
import com.phms.app.monitoring.InteractionSourceRef
import com.phms.app.monitoring.MedicationId
import com.phms.app.monitoring.MedicationName
import com.phms.app.monitoring.UnavailableInteractionSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** Series identity and owner-scoped comparison of active medications (drug interactions, Stage 1). */
class MedicationInteractionCheckerTest {
    private val alice = 1L
    private val bob = 2L
    private val checker = MedicationInteractionChecker(DemoInteractionSource)

    private fun dose(id: Long, owner: Long, series: Long, name: String) = ActiveDose(id, owner, series, name)

    @Test
    fun seriesIdsAreStableAndFallBackDeterministically() {
        assertEquals(10L, MedicationSeries.idOf(doseId = 10, storedSeries = null)) // A first dose, or a pre-existing row.
        assertEquals(10L, MedicationSeries.idOf(doseId = 14, storedSeries = 10)) // A successor continues its series.
        assertThrows(IllegalArgumentException::class.java) { MedicationSeries.idOf(0, null) }
        assertThrows(IllegalArgumentException::class.java) { MedicationSeries.idOf(5, 0) }
    }

    @Test
    fun severalOpenDosesOfOneSeriesCountOnceAndSameNamedSeriesStayDistinct() {
        val doses = listOf(
            dose(20, alice, 10, "Warfarin"), dose(21, alice, 10, "Warfarin"), // Two open doses of one series.
            dose(30, alice, 30, "Warfarin"), // Another series with the same name: not merged.
            dose(40, alice, 40, "Ibuprofen")
        )
        val series = ActiveMedications.series(alice, doses)
        assertEquals(listOf(10L, 30L, 40L), series.map { it.id.value })
        val check = checker.check(alice, MedicationName(MedicationId(50), "Aspirin"), doses)
        assertEquals(listOf("10-50", "30-50"), check.findings.map { it.pair.key }) // One finding per series, not per dose.
        assertEquals(listOf(40L), check.notListed.map { it.value })
        assertEquals(InteractionCheck.Outcome.LIFE_THREATENING_LISTED, check.outcome)
    }

    @Test
    fun onlyTheOwnersMedicationsAreEverCompared() {
        val doses = listOf(dose(20, bob, 20, "Warfarin"), dose(30, alice, 30, "Lisinopril"))
        val check = checker.check(alice, MedicationName(MedicationId(50), "Aspirin"), doses)
        assertTrue(check.findings.isEmpty()) // Bob's warfarin is invisible to Alice.
        assertEquals(listOf(30L), check.notListed.map { it.value })
        assertEquals(InteractionCheck.Outcome.NONE_LISTED, check.outcome)
        assertThrows(IllegalArgumentException::class.java) { checker.checkDose(alice, dose(20, bob, 20, "Warfarin"), doses) }
    }

    @Test
    fun anExistingDoseIsComparedAsItsSeriesAndNeverAgainstItself() {
        val doses = listOf(dose(20, alice, 10, "Clarithromycin"), dose(31, alice, 31, "Simvastatin"), dose(32, alice, 32, "Demo Medicine"))
        val check = checker.checkDose(alice, doses[0], doses)
        assertEquals(listOf("10-31"), check.findings.map { it.pair.key })
        assertEquals(listOf(32L), check.unknown.map { it.value })
        assertFalse(check.findings.any { it.pair.low == it.pair.high })
        val alone = checker.checkDose(alice, doses[0], listOf(doses[0]))
        assertEquals(InteractionCheck.Outcome.NONE_LISTED, alone.outcome)
    }

    @Test
    fun anUnavailableSourceIsReportedAsUnavailable() {
        val offline = MedicationInteractionChecker(UnavailableInteractionSource(InteractionSourceRef("future-source", "1")))
        val check = offline.check(alice, MedicationName(MedicationId(50), "Aspirin"), listOf(dose(20, alice, 20, "Warfarin")))
        assertEquals(InteractionCheck.Outcome.UNAVAILABLE, check.outcome)
    }

    @Test
    fun dosesAreRedactedInLogs() {
        assertFalse(dose(20, alice, 10, "Warfarin").toString().contains("Warfarin"))
    }
}
