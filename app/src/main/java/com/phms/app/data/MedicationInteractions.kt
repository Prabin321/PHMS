package com.phms.app.data

import androidx.room.withTransaction
import com.phms.app.monitoring.ConflictFinding
import com.phms.app.monitoring.ConflictTrigger
import com.phms.app.monitoring.DesigneeDirectory
import com.phms.app.monitoring.MonitoringEventWriter
import com.phms.app.monitoring.InteractionCheck
import com.phms.app.monitoring.MedicationPair
import com.phms.app.monitoring.InteractionMatcher
import com.phms.app.monitoring.InteractionSource
import com.phms.app.monitoring.MedicationId
import com.phms.app.monitoring.MedicationName

/*
 * Drug interactions, Stage 1 (MED-002 / MON-001 / MON-002 groundwork). Pure comparison of one
 * medication with the same owner's other ACTIVE medication series, through the existing
 * InteractionMatcher and any InteractionSource. Stage 2 uses it from MedicationRepository
 * (scheduling) and MedicationReminderEngine (dose time); nothing here writes or notifies.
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

/**
 * What the owner is shown before a medicine is scheduled (MED-002), computed with a placeholder id
 * for the not-yet-saved candidate. [sameDecisionAs] compares two reviews by everything the owner
 * decided on (each other series' result and source entry, and the candidate name), so a decision
 * made on stale data is detected inside the save transaction. Names are held for in-app display to
 * the signed-in owner only; `toString` is redacted.
 */
internal class InteractionReview private constructor(
    val check: InteractionCheck,
    private val candidate: com.phms.app.monitoring.DrugName?,
    /** Other active series' display names by series id (shown only inside the signed-in app). */
    val names: Map<Long, String>
) {
    val outcome: InteractionCheck.Outcome get() = check.outcome

    /** Each listed finding as (other series id, source entry id, life-threatening per source). */
    val listed: List<Triple<Long, String, Boolean>>
        get() = check.findings.map { finding ->
            val other = if (finding.pair.low.value == PLACEHOLDER) finding.pair.high.value else finding.pair.low.value
            Triple(other, finding.classification.entryId, finding.classification.lifeThreateningPerSource)
        }

    private val fingerprint: String
        get() = listOf(
            candidate?.normalized ?: "",
            listed.sortedBy { it.first }.joinToString { "${it.first}:${it.second}:${it.third}" },
            check.notListed.joinToString { "${it.value}" }, check.unknown.joinToString { "${it.value}" },
            check.sameName.joinToString { "${it.value}" }, check.unavailable.joinToString { "${it.value}" },
            "${check.source.sourceId}/${check.source.version}"
        ).joinToString("|")

    fun sameDecisionAs(other: InteractionReview): Boolean = fingerprint == other.fingerprint

    /**
     * This review's listed life-threatening findings re-keyed to the candidate's real series id once
     * it is saved: the same validated source answers (entry and classification), no new lookup. The
     * pair is canonicalized again, so ordering stays correct whatever the new id is.
     */
    fun lifeThreateningFindingsFor(seriesId: Long): List<ConflictFinding> {
        require(seriesId in 1 until PLACEHOLDER) { "Invalid series id" }
        return check.lifeThreatening.map { finding ->
            val other = if (finding.pair.low.value == PLACEHOLDER) finding.pair.high else finding.pair.low
            ConflictFinding(MedicationPair.of(other, MedicationId(seriesId)), finding.classification, finding.wording)
        }
    }

    override fun toString(): String = "InteractionReview(outcome=$outcome, listed=${listed.size})"

    companion object {
        /** Placeholder id of the unsaved candidate; above every real row id, never persisted. */
        const val PLACEHOLDER = Long.MAX_VALUE

        fun of(checker: MedicationInteractionChecker, ownerId: Long, name: String, open: Collection<CareRecord>): InteractionReview {
            val doses = ActiveMedications.fromRecords(ownerId, open)
            val check = checker.check(ownerId, MedicationName(MedicationId(PLACEHOLDER), name), doses)
            val names = ActiveMedications.series(ownerId, doses).associate { it.id.value to it.name }
            return InteractionReview(check, com.phms.app.monitoring.DrugName.of(name), names)
        }
    }
}

/**
 * PROVISIONAL demonstration policy for MED-002 (team decision pending; docs/engineering.md). The
 * SRA defines Verify ("verify the medicine (clear the issue) before it can be scheduled"); here
 * Verify means only that the owner **acknowledged a PHMS demonstration warning**. It is not medical
 * clearance and PHMS never states that a medicine is safe.
 * - NONE_LISTED: may be saved (shown as "no interaction listed in the demonstration data").
 * - LISTED / LIFE_THREATENING_LISTED (moderate or life-threatening): only after acknowledgment.
 * - INCOMPLETE (a medicine the demonstration data cannot assess): only after acknowledgment.
 * - UNAVAILABLE (the check could not be completed): not saved; never bypassed.
 */
internal object InteractionPolicy {
    enum class Decision { SAVE, SAVE_AFTER_ACKNOWLEDGMENT, DO_NOT_SAVE }

    fun decide(review: InteractionReview): Decision = when (review.outcome) {
        InteractionCheck.Outcome.NONE_LISTED -> Decision.SAVE
        InteractionCheck.Outcome.LISTED, InteractionCheck.Outcome.LIFE_THREATENING_LISTED, InteractionCheck.Outcome.INCOMPLETE ->
            Decision.SAVE_AFTER_ACKNOWLEDGMENT
        InteractionCheck.Outcome.UNAVAILABLE -> Decision.DO_NOT_SAVE
    }
}

/**
 * MON-001 / MON-002 dose-time interaction checks, durable and recoverable. Each dose's state lives
 * in its schedule JSON ([DoseCheck]), which outlives the reminder lifecycle, and changes only in a
 * transaction together with the MedicationConflict events it records (alert plus owner delivery,
 * through [MonitoringRecorder]): a failure anywhere rolls both back, so a check is never marked done
 * without its alerts, and never lost. Owners come from the stored rows; no session is used.
 *
 * - Not yet due: `now < dose time`; nothing happens.
 * - Due (pending, or failed with its retry time reached): the dose's series is compared with the
 *   owner's other active series. Listed life-threatening pairs are recorded (the key dose + pair and
 *   the unique index make repeats idempotent). Every comparison answered -> [DoseCheck.Checked];
 *   any unavailable comparison -> [DoseCheck.Failed] with capped backoff (pairs that were answered
 *   are still recorded; the retry records the rest).
 * - Checked: never checked again, so no new events after completion.
 * - Legacy rows with no state: an open (Recorded) dose is pending; a finished one is not required.
 */
internal class DoseInteractionChecks(
    private val database: PhmsDatabase,
    source: InteractionSource,
    private val designees: DesigneeDirectory = RoomDesigneeDirectory(database)
) {
    private val dao = database.careDao()
    private val checker = MedicationInteractionChecker(source)

    enum class State { GONE, MALFORMED, NOT_REQUIRED, NOT_YET_DUE, WAITING_FOR_RETRY, CHECKED, RETRY_SCHEDULED, ALREADY_CHECKED, LOST_RACE }

    data class Result(val state: State, val recorded: Int = 0)

    private class LostRace : RuntimeException()

    /** Runs dose [doseId]'s check at [nowMillis] if it is due. Throws only on a storage failure (state unchanged). */
    suspend fun run(doseId: Long, nowMillis: Long): Result {
        require(nowMillis > 0) { "Invalid time" }
        return try {
            database.withTransaction {
                val row = dao.byId(doseId)?.takeIf { it.kind == MedicationDoses.KIND } ?: return@withTransaction Result(State.GONE)
                if (row.status == MedicationDoses.PAUSED_AFTER_RESTORE) return@withTransaction Result(State.NOT_REQUIRED)
                val schedule = ReminderSchedule.decode(row.details) ?: return@withTransaction Result(State.MALFORMED)
                if (schedule.restoredHistory) return@withTransaction Result(State.NOT_REQUIRED)
                val state = schedule.doseCheck ?: if (row.status == MedicationDoses.RECORDED) DoseCheck.Pending else null
                when {
                    state == null -> return@withTransaction Result(State.NOT_REQUIRED)
                    state is DoseCheck.Checked -> return@withTransaction Result(State.ALREADY_CHECKED)
                    nowMillis < row.created -> return@withTransaction Result(State.NOT_YET_DUE)
                    state is DoseCheck.Failed && nowMillis < state.retryAt -> return@withTransaction Result(State.WAITING_FOR_RETRY)
                }
                val dose = ActiveDose(row.id, row.userId, MedicationSeries.idOf(row.id, schedule.series), row.title)
                val others = ActiveMedications.fromRecords(row.userId, dao.openDoses(row.userId))
                val check = checker.checkDose(row.userId, dose, others)
                val recorded = check.lifeThreatening.count { finding ->
                    val event = finding.toEvent(row.userId, ConflictTrigger.AtDoseTime(row.id), row.created, nowMillis)
                    MonitoringRecorder.recordInTransaction(database, event, designees) ==
                        MonitoringEventWriter.RecordResult.RECORDED
                }
                val next = if (check.unavailable.isEmpty()) DoseCheck.Checked(nowMillis) else {
                    val attempts = ((state as? DoseCheck.Failed)?.attempts ?: 0) + 1
                    DoseCheck.Failed(attempts, nowMillis, MedicationReminderPolicy.plus(nowMillis, backoff(attempts)))
                }
                if (dao.updateDoseCheck(row.id, row.details, schedule.copy(doseCheck = next).encode()) != 1) throw LostRace()
                Result(if (next is DoseCheck.Checked) State.CHECKED else State.RETRY_SCHEDULED, recorded)
            }
        } catch (_: LostRace) {
            Result(State.LOST_RACE) // Another runner changed the row first; its transaction decides.
        }
    }

    /**
     * Runs every due check of every account (app start, boot, the periodic worker). Pages by id, so
     * rows waiting for a retry never hide later due ones, and stops after [maxRows]. A storage
     * failure on one dose leaves it pending and moves on. Returns the number of events recorded.
     */
    suspend fun sweep(nowMillis: Long, maxRows: Int = 500): Int {
        var recorded = 0
        var scanned = 0
        var afterId = 0L
        while (scanned < maxRows) {
            val page = dao.doseCheckCandidates(nowMillis, afterId, minOf(100, maxRows - scanned))
            if (page.isEmpty()) break
            for (row in page) {
                scanned++
                recorded += try {
                    run(row.id, nowMillis).recorded
                } catch (cancelled: kotlinx.coroutines.CancellationException) {
                    throw cancelled
                } catch (_: RuntimeException) {
                    0 // Durable: still pending; retried on the next sweep.
                }
            }
            afterId = page.last().id
        }
        return recorded
    }

    companion object {
        private const val FIRST_RETRY_MILLIS = 15 * 60_000L
        private const val MAX_RETRY_MILLIS = 24 * 60 * 60_000L

        /** 15 min, 30 min, 1 h, … capped at 24 h: bounded, never a tight loop. */
        fun backoff(attempts: Int): Long {
            require(attempts >= 1) { "Invalid attempt" }
            var delay = FIRST_RETRY_MILLIS
            repeat(minOf(attempts - 1, 16)) { delay = minOf(delay * 2, MAX_RETRY_MILLIS) }
            return delay
        }
    }
}
