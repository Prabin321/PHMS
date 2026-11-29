package com.phms.app.data

import androidx.room.withTransaction
import com.phms.app.monitoring.ConflictTrigger
import com.phms.app.monitoring.DemoInteractionSource
import com.phms.app.monitoring.DesigneeDirectory
import com.phms.app.monitoring.MissedDoseCause
import com.phms.app.monitoring.InteractionSource
import com.phms.app.monitoring.MedicationId
import com.phms.app.monitoring.MedicationName
import com.phms.app.monitoring.MonitoringEventWriter
import com.phms.app.monitoring.MonitoringEvent
import com.phms.app.session.SessionBinding
import com.phms.app.session.SessionDisplay
import com.phms.app.session.SessionSnapshot
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import org.json.JSONObject

/*
 * Medication (Mark's module) on the shared Room v11 `care_records` table, integrated with
 * Monitoring. One `care_records` row of kind "medication" is ONE scheduled dose; the next dose is a
 * new row created when this one finishes. Its id is the stable dose reference used in Monitoring
 * event keys (`v1:missed-dose:{id}`). There is no separate medication-series id in v11 (see
 * docs/engineering.md, integration notes).
 */

/**
 * Dose schedule stored as JSON in `care_records.details` (Mark's format), plus reminder state that
 * must survive process death and reboot (older rows without it decode as 0 / null):
 * - [remindersSent]: MED-003 reminders **accepted by Android** (posting succeeded). A refused or
 *   failed post never counts. Acceptance does not mean the user saw it.
 * - [lastReminderAt]: when the last accepted reminder was posted.
 * - [series]: the medication series this dose continues (the first dose's row id); see
 *   [MedicationSeries]. Absent on a first dose and on rows written before it existed.
 * - [reservation] / [reservedAt]: a short-lived claim by one alarm callback that is about to post,
 *   so duplicate callbacks cannot both post or both count. A reservation older than
 *   `MedicationReminderPolicy.RESERVATION_TIMEOUT_MILLIS` is abandoned (its process died) and may
 *   be taken over.
 */
internal data class ReminderSchedule(
    val dosage: String,
    val frequency: String,
    val time: LocalTime,
    val start: LocalDate,
    val end: LocalDate,
    val remindersSent: Int = 0,
    val lastReminderAt: Long? = null,
    val reservation: String? = null,
    val reservedAt: Long? = null,
    val series: Long? = null,
    /** When the owner acknowledged a PHMS demonstration interaction warning to schedule this medication (provisional Verify). */
    val interactionAcknowledgedAt: Long? = null,
    /** MON-001 / MON-002: this dose's dose-time interaction check (null on rows written before it existed). */
    val doseCheck: DoseCheck? = null,
    /** A restored historical dose preserves its check for inspection but is never checked again. */
    val restoredHistory: Boolean = false
) {
    fun encode(): String = JSONObject().put("dosage", dosage).put("frequency", frequency).put("time", time.toString())
        .put("start", start.toString()).put("end", end.toString()).put("reminders", remindersSent)
        .apply {
            lastReminderAt?.let { put("lastReminder", it) }
            reservation?.let { put("reservation", it) }
            reservedAt?.let { put("reservedAt", it) }
            series?.let { put("series", it) }
            interactionAcknowledgedAt?.let { put("interactionAck", it) }
            if (restoredHistory) put("restoredHistory", true)
            when (val check = doseCheck) {
                null -> Unit
                DoseCheck.Pending -> put("doseCheck", "pending")
                is DoseCheck.Failed -> put("doseCheck", "failed").put("doseCheckAttempts", check.attempts)
                    .put("doseCheckAt", check.lastAt).put("doseCheckRetryAt", check.retryAt)
                is DoseCheck.Checked -> put("doseCheck", "checked").put("doseCheckAt", check.at)
            }
        }.toString()

    /** The same schedule with no reminder state (for a successor dose); the series is kept; its own dose-time check is pending. */
    fun fresh(): ReminderSchedule =
        copy(remindersSent = 0, lastReminderAt = null, reservation = null, reservedAt = null,
            doseCheck = DoseCheck.Pending, restoredHistory = false)

    /** True only for a dose scheduled on the prescription's final calendar date, or a one-time prescription. */
    fun isFinalOccurrence(scheduledAt: Long, zone: ZoneId = ZoneId.systemDefault()): Boolean =
        frequency == "Once" || Instant.ofEpochMilli(scheduledAt).atZone(zone).toLocalDate() == end

    fun at(date: LocalDate, zone: ZoneId = ZoneId.systemDefault()): Long = date.atTime(time).atZone(zone).toInstant().toEpochMilli()

    fun first(now: Long, zone: ZoneId = ZoneId.systemDefault()): Long? {
        var date = maxOf(start, Instant.ofEpochMilli(now).atZone(zone).toLocalDate())
        if (at(date, zone) <= now) date = date.plusDays(1)
        return if (date <= end) at(date, zone) else null
    }

    /**
     * The successor of the dose scheduled at [previous], finished at [now]: the first daily
     * occurrence after [previous] whose reminder window has not already passed, i.e. at or after
     * `now - windowMillis`, within the date range. A callback that is a few minutes or hours late
     * therefore yields the very next occurrence; one that is days late (device off) skips the
     * occurrences whose window has passed instead of creating a backlog of overdue doses. Skipped
     * occurrences are not recorded (team decision, see engineering.md). "Once" has no successor.
     */
    fun next(previous: Long, now: Long, windowMillis: Long, zone: ZoneId = ZoneId.systemDefault()): Long? {
        if (frequency == "Once") return null
        require(windowMillis >= 0) { "Invalid window" }
        val earliest = if (now < Long.MIN_VALUE + windowMillis) Long.MIN_VALUE else now - windowMillis
        val afterPrevious = Instant.ofEpochMilli(previous).atZone(zone).toLocalDate().plusDays(1)
        var date = maxOf(afterPrevious, Instant.ofEpochMilli(earliest).atZone(zone).toLocalDate(), start)
        repeat(3) { // At most two steps: the earliest date's occurrence may fall before the bounds.
            if (date > end) return null
            val at = at(date, zone)
            if (at > previous && at >= earliest) return at
            date = date.plusDays(1)
        }
        return null
    }

    companion object {
        fun decode(text: String): ReminderSchedule? = runCatching {
            val j = JSONObject(text)
            ReminderSchedule(
                j.getString("dosage"), j.getString("frequency"), LocalTime.parse(j.getString("time")),
                LocalDate.parse(j.getString("start")), LocalDate.parse(j.getString("end")), j.optInt("reminders", 0),
                if (j.has("lastReminder")) j.getLong("lastReminder") else null,
                if (j.has("reservation")) j.getString("reservation") else null,
                if (j.has("reservedAt")) j.getLong("reservedAt") else null,
                if (j.has("series")) j.getLong("series") else null,
                if (j.has("interactionAck")) j.getLong("interactionAck") else null,
                decodeDoseCheck(j),
                if (j.has("restoredHistory")) j.get("restoredHistory") as Boolean else false
            ).also {
                require((it.series ?: 1) > 0)
                require(it.remindersSent >= 0 && (it.lastReminderAt ?: 0) >= 0)
                require((it.reservation == null) == (it.reservedAt == null) && (it.reservedAt ?: 0) >= 0)
            }
        }.getOrNull()
    }
}

/**
 * Reminder policy. The SRA (MED-003) fixes "repeat while the alert count is below 5"; it sets no
 * interval, overdue limit or recurrence rule, so those values are team decisions (engineering.md).
 */
internal object MedicationReminderPolicy {
    /** MED-003: up to this many reminders accepted by Android. */
    const val MAX_REMINDERS = 5
    /** Between reminders (Mark's prototype used 60 s for emulator testing). */
    const val INTERVAL_MILLIS = 5 * 60_000L
    /** The time five reminders take; a successor dose never starts further back than this. */
    const val WINDOW_MILLIS = MAX_REMINDERS * INTERVAL_MILLIS
    /** While notifications are blocked the dose is re-checked this often (the periodic worker also re-arms). */
    const val BLOCKED_RECHECK_MILLIS = 15 * 60_000L
    /** A dose still open this long after its time is finalized as overdue-undelivered (not missed). */
    const val OVERDUE_LIMIT_MILLIS = 24 * 60 * 60_000L
    /** A reservation older than this belongs to a callback that died before finishing. */
    const val RESERVATION_TIMEOUT_MILLIS = 60_000L

    /** Overflow-safe `at + delta` for non-negative deltas. */
    fun plus(at: Long, delta: Long): Long = if (at > Long.MAX_VALUE - delta) Long.MAX_VALUE else at + delta
}

/**
 * Durable state of one dose's MON-001 / MON-002 dose-time interaction check, independent of the
 * dose's reminder status (it survives Taken, Missed and Overdue). "Not yet due" is derived from the
 * dose time. [Checked] means the source answered every comparison; it is NOT a safety statement.
 */
internal sealed interface DoseCheck {
    /** Required and not yet performed. */
    data object Pending : DoseCheck

    /** The last attempt could not complete (the source was unavailable for at least one comparison). */
    data class Failed(val attempts: Int, val lastAt: Long, val retryAt: Long) : DoseCheck {
        init {
            require(attempts >= 1 && lastAt > 0 && retryAt >= lastAt) { "Invalid failed check" }
        }
    }

    /** Completed at [at]: every comparison was answered (listed, not listed or unknown medicine). */
    data class Checked(val at: Long) : DoseCheck {
        init {
            require(at > 0) { "Invalid check time" }
        }
    }
}

/** Strict: an unknown state or a missing field makes the whole schedule malformed (never guessed). */
private fun decodeDoseCheck(j: JSONObject): DoseCheck? {
    if (!j.has("doseCheck")) {
        require(!j.has("doseCheckAttempts") && !j.has("doseCheckAt") && !j.has("doseCheckRetryAt")) { "Stray dose-check fields" }
        return null
    }
    return when (j.getString("doseCheck")) {
        "pending" -> DoseCheck.Pending.also { require(!j.has("doseCheckAttempts") && !j.has("doseCheckAt") && !j.has("doseCheckRetryAt")) }
        "failed" -> DoseCheck.Failed(j.getInt("doseCheckAttempts"), j.getLong("doseCheckAt"), j.getLong("doseCheckRetryAt"))
        "checked" -> DoseCheck.Checked(j.getLong("doseCheckAt")).also { require(!j.has("doseCheckAttempts") && !j.has("doseCheckRetryAt")) }
        else -> throw IllegalArgumentException("Unknown dose-check state")
    }
}

internal object MedicationDoses {
    const val KIND = "medication"
    const val RECORDED = "Recorded"
    const val PAUSED_AFTER_RESTORE = "Paused after restore"
    const val SKIPPED_DURING_RESUME = "Skipped when reminders resumed"
    const val TAKEN_SELF_REPORTED = "Taken (self-reported)"
    const val MISSED_SELF_REPORTED = "Missed (self-reported)"
    /** MED-005: no response after `MedicationReminderPolicy.MAX_REMINDERS` reminders that Android accepted. */
    const val MISSED_UNACKNOWLEDGED = "Missed (unacknowledged)"
    /**
     * Overdue, NOT missed: the dose's overdue limit passed before five reminders could be delivered
     * (for example, notifications were blocked). MED-005 requires that a reminder "was sent and not
     * answered", so this records no Monitoring event and notifies no one. Escalation is a team decision.
     */
    const val OVERDUE_REMINDERS_NOT_DELIVERED = "Overdue (reminders could not be delivered)"

    /** Statuses that are missed doses (MON-003 events). */
    val MISSED_STATUSES = setOf(MISSED_SELF_REPORTED, MISSED_UNACKNOWLEDGED)
    val FINAL_STATUSES = setOf(TAKEN_SELF_REPORTED, OVERDUE_REMINDERS_NOT_DELIVERED) + MISSED_STATUSES


    sealed interface Finish {
        /** The dose moved to its final status; [next] is the next scheduled dose, if any (needs an alarm). */
        data class Done(val next: CareRecord?) : Finish
        /** Already finished (taken, missed, or a concurrent callback won): nothing changed. */
        data object AlreadyFinished : Finish
        data object NotFound : Finish
    }

    /**
     * Finishes dose [id] of [ownerId] as [status], atomically: the status compare-and-set, the
     * taken acknowledgement time, the MON-003 missed-dose Monitoring event (alert plus owner
     * delivery, through [MonitoringRecorder]) and the next dose all commit or roll back together.
     * Only the first of concurrent or duplicate callbacks changes anything. [authorize] runs inside
     * the transaction after every write (the interactive session check; a no-op for background
     * reminders, whose owner is the persisted row's).
     */
    suspend fun finish(
        database: PhmsDatabase, id: Long, ownerId: Long, status: String, nowMillis: Long,
        authorize: () -> Unit = {},
        designees: DesigneeDirectory = RoomDesigneeDirectory(database)
    ): Finish {
        require(status in FINAL_STATUSES) { "Not a final dose status" }
        require(nowMillis > 0) { "Invalid time" }
        return database.withTransaction {
            authorize()
            val dao = database.careDao()
            val record = dao.find(id, ownerId)?.takeIf { it.kind == KIND } ?: return@withTransaction Finish.NotFound
            if (record.status != RECORDED) return@withTransaction Finish.AlreadyFinished
            if (dao.status(id, ownerId, status) != 1) return@withTransaction Finish.AlreadyFinished
            if (status == TAKEN_SELF_REPORTED) dao.recordAcknowledgement(id, ownerId, nowMillis)
            if (status in MISSED_STATUSES) { // Overdue-undelivered and taken doses record no Monitoring event.
                val event = MonitoringEvent.MissedDose(ownerId, id, record.created, nowMillis)
                // Designee Stage 3: the persisted owner's eligible contacts, in this transaction. Only an
                // unanswered-reminder miss qualifies by default; a self-reported miss stays owner-only.
                val cause = if (status == MISSED_UNACKNOWLEDGED) MissedDoseCause.NOT_ACKNOWLEDGED else MissedDoseCause.SELF_REPORTED
                MonitoringRecorder.recordInTransaction(database, event, designees, missedDoseCause = cause)
            }
            val next = ReminderSchedule.decode(record.details)?.let { schedule ->
                schedule.next(record.created, nowMillis, MedicationReminderPolicy.WINDOW_MILLIS)?.let { at ->
                    // The successor continues this dose's series (stable identity across recurring doses).
                    val continued = schedule.fresh().copy(series = MedicationSeries.idOf(record.id, schedule.series))
                    val fresh = record.copy(id = 0, created = at, status = RECORDED, details = continued.encode())
                    fresh.copy(id = dao.insert(fresh))
                }
            }
            authorize() // Throwing here rolls everything back.
            Finish.Done(next)
        }
    }
}

/**
 * Session-bound Medication data for the Medication screen, like VitalSignsRepository: reads are
 * session-tagged snapshots for a SessionDisplay, and every write re-checks the session before and
 * at the end of its transaction (the authorization point), always scoped to [userId].
 */
internal class MedicationRepository(
    private val database: PhmsDatabase,
    private val session: SessionBinding,
    private val interactions: InteractionSource = DemoInteractionSource,
    private val designees: DesigneeDirectory = RoomDesigneeDirectory(database)
) {
    val userId: Long get() = session.userId
    private val dao = database.careDao()
    private val checker = MedicationInteractionChecker(interactions)

    fun isSessionCurrent(): Boolean = session.isCurrent()

    fun newDosesDisplay(): SessionDisplay<List<CareRecord>> = SessionDisplay(session, emptyList())

    fun newTypesDisplay(): SessionDisplay<List<MedicineTypeOption>> = SessionDisplay(session, emptyList())

    fun observeDoses(): Flow<SessionSnapshot<List<CareRecord>>> = session.observe(dao.observe(userId, MedicationDoses.KIND))

    fun observeMedicineTypes(): Flow<SessionSnapshot<List<MedicineTypeOption>>> = session.observe(database.medicineTypeDao().observeAvailable(userId))

    /**
     * MED-002 step 1: checks a proposed medicine against this account's active medication series
     * in the demonstration data, without saving anything. The returned review is what the user is
     * shown and must be passed back to [scheduleDose].
     */
    suspend fun reviewInteractions(name: String): InteractionReview {
        session.requireCurrent()
        val review = InteractionReview.of(checker, userId, name, dao.openDoses(userId))
        session.requireCurrent()
        return review
    }

    sealed interface ScheduleResult {
        /** Saved and scheduled; [conflictAlerts] life-threatening demo conflicts were sent to Monitoring. */
        data class Scheduled(val dose: CareRecord, val conflictAlerts: Int) : ScheduleResult
        /** The account's medications changed since [review]; nothing was saved. Show [current] instead. */
        data class InteractionsChanged(val current: InteractionReview) : ScheduleResult
        /** The review needs the owner's acknowledgment (Verify) and none was given; nothing was saved. */
        data class NeedsAcknowledgment(val review: InteractionReview) : ScheduleResult
        /** The check could not be completed; under the provisional policy nothing is saved. */
        data class CheckUnavailable(val review: InteractionReview) : ScheduleResult
    }

    private class Abort(val result: ScheduleResult) : RuntimeException()

    /**
     * MED-001 / MED-002 step 2: saves the medicine only if the interaction check, repeated inside
     * this authorized transaction, still matches the [review] the user saw (otherwise nothing is
     * saved and the current review is returned), and only as [InteractionPolicy] allows:
     * [acknowledged] is the owner's Verify of a demonstration warning, not medical clearance.
     * Listed life-threatening demo conflicts become MedicationConflict events (AtScheduling the new
     * series) recorded through [MonitoringRecorder] in the same transaction, so the medicine and
     * its alerts commit or roll back together. The final session check stays the authorization point.
     */
    suspend fun scheduleDose(
        name: String, schedule: ReminderSchedule, firstAt: Long, review: InteractionReview, acknowledged: Boolean, nowMillis: Long
    ): ScheduleResult {
        require(name.isNotBlank() && firstAt > 0 && nowMillis > 0) { "Invalid dose" }
        session.requireCurrent()
        return try {
            database.withTransaction {
                session.requireCurrent()
                val open = dao.openDoses(userId)
                val current = InteractionReview.of(checker, userId, name, open)
                if (!current.sameDecisionAs(review)) throw Abort(ScheduleResult.InteractionsChanged(current))
                when (InteractionPolicy.decide(current)) {
                    InteractionPolicy.Decision.SAVE -> Unit
                    InteractionPolicy.Decision.SAVE_AFTER_ACKNOWLEDGMENT ->
                        if (!acknowledged) throw Abort(ScheduleResult.NeedsAcknowledgment(current))
                    InteractionPolicy.Decision.DO_NOT_SAVE -> throw Abort(ScheduleResult.CheckUnavailable(current))
                }
                val acknowledgedAt = if (InteractionPolicy.decide(current) == InteractionPolicy.Decision.SAVE_AFTER_ACKNOWLEDGMENT) nowMillis else null
                // Its own dose-time check (MON-001 / MON-002) is pending from the start.
                val stored = schedule.copy(interactionAcknowledgedAt = acknowledgedAt, doseCheck = DoseCheck.Pending)
                val record = CareRecord(userId = userId, kind = MedicationDoses.KIND, title = name.trim(), details = stored.encode(),
                    status = MedicationDoses.RECORDED, created = firstAt)
                val saved = record.copy(id = dao.insert(record))
                // The one authoritative evaluation is `current` (validated against the review above);
                // its findings are re-keyed to the real series id. The source is not queried again.
                var alerts = 0
                for (finding in current.lifeThreateningFindingsFor(saved.id)) {
                    val event = finding.toEvent(userId, ConflictTrigger.AtScheduling(MedicationId(saved.id)), nowMillis, nowMillis)
                    if (MonitoringRecorder.recordInTransaction(database, event, designees) ==
                        MonitoringEventWriter.RecordResult.RECORDED) alerts++
                }
                session.requireCurrent() // Throwing here rolls the medicine and its alerts back.
                ScheduleResult.Scheduled(saved, alerts)
            }
        } catch (abort: Abort) {
            abort.result
        }
    }

    suspend fun markTaken(id: Long, nowMillis: Long): MedicationDoses.Finish = finish(id, MedicationDoses.TAKEN_SELF_REPORTED, nowMillis)

    enum class ResumeBlocked { NOT_PAUSED, NO_FUTURE_DOSE, REVIEW_REQUIRED }

    sealed interface ResumeResult {
        data class Resumed(val dose: CareRecord) : ResumeResult
        data class Blocked(val reason: ResumeBlocked) : ResumeResult
    }

    suspend fun resumeRestoredDose(id: Long, now: Long): ResumeResult = authorizedWrite {
        val record = dao.find(id, userId)
        if (record == null || record.kind != MedicationDoses.KIND || record.status != MedicationDoses.PAUSED_AFTER_RESTORE) {
            return@authorizedWrite ResumeResult.Blocked(ResumeBlocked.NOT_PAUSED)
        }
        val schedule = ReminderSchedule.decode(record.details)?.takeIf {
            it.dosage.isNotBlank() && it.frequency in setOf("Once", "Daily") && it.start <= it.end
        } ?: return@authorizedWrite ResumeResult.Blocked(ResumeBlocked.NO_FUTURE_DOSE)
        val at = if (schedule.frequency == "Once") {
            schedule.first(now)?.takeIf { it == record.created }
        } else schedule.first(maxOf(now, record.created - 1))
        if (at == null) return@authorizedWrite ResumeResult.Blocked(ResumeBlocked.NO_FUTURE_DOSE)
        val open = dao.openDoses(userId)
        val review = InteractionReview.of(checker, userId, record.title, open)
        if (InteractionPolicy.decide(review) != InteractionPolicy.Decision.SAVE || review.check.sameName.isNotEmpty()) {
            return@authorizedWrite ResumeResult.Blocked(ResumeBlocked.REVIEW_REQUIRED)
        }
        val fresh = schedule.fresh().copy(interactionAcknowledgedAt = null)
        if (at != record.created) {
            val history = schedule.copy(restoredHistory = true).encode()
            check(dao.archiveRestoredDose(id, userId, history) == 1)
            val next = record.copy(id = 0, created = at, status = MedicationDoses.RECORDED,
                details = fresh.copy(series = MedicationSeries.idOf(id, schedule.series)).encode())
            return@authorizedWrite ResumeResult.Resumed(next.copy(id = dao.insert(next)))
        }
        val details = fresh.encode()
        check(dao.resumeRestoredDose(id, userId, details, at) == 1)
        ResumeResult.Resumed(record.copy(details = details, status = MedicationDoses.RECORDED))
    }

    suspend fun markMissed(id: Long, nowMillis: Long): MedicationDoses.Finish = finish(id, MedicationDoses.MISSED_SELF_REPORTED, nowMillis)

    private suspend fun finish(id: Long, status: String, nowMillis: Long): MedicationDoses.Finish {
        session.requireCurrent()
        return MedicationDoses.finish(database, id, userId, status, nowMillis, authorize = { session.requireCurrent() }, designees = designees)
    }

    private suspend fun <T> authorizedWrite(write: suspend () -> T): T {
        session.requireCurrent()
        return database.withTransaction {
            session.requireCurrent()
            val result = write()
            session.requireCurrent()
            result
        }
    }
}

/**
 * Session-bound Communication data (Mark's screen): this account's doctors, recorded replies and
 * outgoing hand-off history, and its validated Monitoring alerts. Writes re-check the session at
 * the end of their transaction. Nothing here sends a message: composers are opened by the screen,
 * and opening one is recorded only as "Composer opened", never as delivered.
 */
internal class CommunicationRepository(private val database: PhmsDatabase, private val session: SessionBinding) {
    val userId: Long get() = session.userId
    private val dao = database.careDao()

    fun isSessionCurrent(): Boolean = session.isCurrent()

    /** A display for one of this repository's observations ([empty] is shown when nothing may be). */
    fun <T : Any> newDisplay(empty: T): SessionDisplay<T> = SessionDisplay(session, empty)

    fun observeDoctors(): Flow<SessionSnapshot<List<DoctorEntity>>> = session.observe(database.doctorDao().observeForUser(userId))

    /** Only non-revoked contacts from the signed-in account can appear in Communication. */
    fun observeEmergencyContacts(): Flow<SessionSnapshot<List<StoredDesignee>>> = session.observe(
        dao.observeDesignees(userId).map { rows -> rows.mapNotNull(DesigneeRecords::decode).filter { !it.revoked } }
    )

    /** Revalidate the contact revision at click time to prevent sending to a revoked/edited number. */
    suspend fun currentEmergencyContact(id: Long, revision: Long): StoredDesignee? {
        session.requireCurrent()
        val contact = dao.designee(id, userId)?.let(DesigneeRecords::decode)
        session.requireCurrent()
        return contact?.takeIf { !it.revoked && it.revision == revision }
    }

    fun observeReplies(): Flow<SessionSnapshot<List<CareRecord>>> = session.observe(dao.observe(userId, REPLY))

    fun observeOutgoing(): Flow<SessionSnapshot<List<CareRecord>>> = session.observe(dao.observe(userId, OUTGOING))

    /** Only alerts that validate (the same mapper as the Alerts screen); never raw rows or ids. */
    fun observeAlerts(): Flow<SessionSnapshot<List<com.phms.app.monitoring.AlertRecord>>> = session.observe(
        database.monitoringDao().observeAlerts(userId).map { rows ->
            rows.mapNotNull(MonitoringRowMapper::alertRecord).filter { it.event.userId == userId }
        }
    )

    suspend fun recordComposerOpened(title: String, body: String): Long = authorizedWrite {
        dao.insert(CareRecord(userId = userId, kind = OUTGOING, title = title, details = body, status = COMPOSER_OPENED))
    }

    suspend fun recordReply(title: String, body: String): Long = authorizedWrite {
        dao.insert(CareRecord(userId = userId, kind = REPLY, title = title, details = body, status = "Unread"))
    }

    suspend fun simulateReply(doctorName: String, postNotification: (Long, SessionBinding) -> Boolean): Boolean {
        val id = recordReply("Simulated reply from $doctorName", "This is a fictional reply for the PHMS demonstration.")
        var posted = false
        // The save has committed. A replaced login must not post its pending notification.
        check(session.runIfCurrent { posted = postNotification(id, session) }) { "Session ended or changed" }
        return posted
    }

    suspend fun markReplyRead(id: Long): Boolean = authorizedWrite { dao.read(id, userId) == 1 }

    private suspend fun <T> authorizedWrite(write: suspend () -> T): T {
        session.requireCurrent()
        return database.withTransaction {
            session.requireCurrent()
            val result = write()
            session.requireCurrent()
            result
        }
    }

    companion object {
        const val REPLY = "communication"
        const val OUTGOING = "outgoing"
        /** Opening an e-mail or SMS app is a hand-off; PHMS cannot observe whether it was sent. */
        const val COMPOSER_OPENED = "Composer opened (not confirmed sent)"
    }
}
