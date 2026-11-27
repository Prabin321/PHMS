package com.phms.app.data

import com.phms.app.monitoring.InteractionCheck
import com.phms.app.monitoring.InteractionMatcher
import com.phms.app.monitoring.InteractionSource
import com.phms.app.monitoring.MedicationId
import com.phms.app.monitoring.MedicationName

/*
 * Drug interactions, Stage 1 (MED-002 / MON-001 / MON-002 groundwork). Pure comparison of one
 * medication with the same owner's other ACTIVE medication series, through the existing
 * InteractionMatcher and any InteractionSource. Nothing here schedules, blocks, verifies, records
 * a Monitoring event or notifies anyone; Stage 2 wires it in (docs/engineering.md).
 */

/**
 * Stable medication-series identity without a schema change. Each `care_records` dose row is one
 * scheduled dose. A series is identified by its FIRST dose's row id: a first dose stores nothing
 * (its own id is the series id), and every successor stores the series it continues in its
 * schedule JSON (`series`). Rows written before this existed decode with the deterministic fallback
 * "series = own row id", so a pre-existing recurring medication starts a new series at each
 * pre-existing dose (documented limitation). Row ids are unique across accounts, and two
 * medications with the same name are separate series because they have separate first rows.
 */
internal object MedicationSeries {
    fun idOf(doseId: Long, storedSeries: Long?): Long {
        require(doseId > 0) { "Invalid dose id" }
        require(storedSeries == null || storedSeries > 0) { "Invalid series id" }
        return storedSeries ?: doseId
    }
}

/** An open dose reduced to what interaction checking needs. `toString` is redacted (no name). */
internal class ActiveDose(val doseId: Long, val ownerId: Long, val seriesId: Long, val name: String) {
    init {
        require(doseId > 0 && ownerId > 0 && seriesId > 0) { "Invalid dose" }
    }

    override fun toString(): String = "ActiveDose(dose=$doseId, series=$seriesId)"
}

internal object ActiveMedications {
    /**
     * [ownerId]'s open doses as [ActiveDose]s: only rows of that owner, of kind "medication",
     * status Recorded and with a decodable schedule. Anything else is ignored, never guessed.
     */
    fun fromRecords(ownerId: Long, records: Collection<CareRecord>): List<ActiveDose> = records
        .filter { it.userId == ownerId && it.kind == MedicationDoses.KIND && it.status == MedicationDoses.RECORDED }
        .mapNotNull { record ->
            val schedule = ReminderSchedule.decode(record.details) ?: return@mapNotNull null
            ActiveDose(record.id, record.userId, MedicationSeries.idOf(record.id, schedule.series), record.title)
        }

    /**
     * One [MedicationName] per distinct active series of [ownerId] (several open doses of one series
     * count once, named by its latest dose), sorted by series id. Doses of other owners are ignored.
     */
    fun series(ownerId: Long, doses: Collection<ActiveDose>): List<MedicationName> = doses
        .filter { it.ownerId == ownerId }
        .groupBy { it.seriesId }
        .map { (seriesId, group) -> MedicationName(MedicationId(seriesId), group.maxBy { it.doseId }.name) }
        .sortedBy { it.id.value }
}

/**
 * Compares one medication series with the same owner's other active series (MED-002 at
 * scheduling, MON-002 at dose time, in Stage 2). Ownership is checked: a candidate of another
 * owner is rejected, and other owners' doses are never compared.
 */
internal class MedicationInteractionChecker(source: InteractionSource) {
    private val matcher = InteractionMatcher(source)

    /** [candidate] (a series id and name of [ownerId]) against [ownerId]'s other active series in [doses]. */
    fun check(ownerId: Long, candidate: MedicationName, doses: Collection<ActiveDose>): InteractionCheck {
        require(ownerId > 0) { "Invalid owner" }
        val active = ActiveMedications.series(ownerId, doses)
        return matcher.check(candidate, active.filter { it.id != candidate.id })
    }

    /** The series of an existing open [dose] of [ownerId] against that owner's other active series. */
    fun checkDose(ownerId: Long, dose: ActiveDose, doses: Collection<ActiveDose>): InteractionCheck {
        require(dose.ownerId == ownerId) { "Dose belongs to another account" }
        return check(ownerId, MedicationName(MedicationId(dose.seriesId), dose.name), doses)
    }
}
