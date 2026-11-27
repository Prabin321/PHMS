package com.phms.app.data

import androidx.room.withTransaction
import com.phms.app.monitoring.AuthorizedDesignees
import com.phms.app.monitoring.EventDeliveryPlan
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
    val series: Long? = null
) {
    fun encode(): String = JSONObject().put("dosage", dosage).put("frequency", frequency).put("time", time.toString())
        .put("start", start.toString()).put("end", end.toString()).put("reminders", remindersSent)
        .apply {
            lastReminderAt?.let { put("lastReminder", it) }
            reservation?.let { put("reservation", it) }
            reservedAt?.let { put("reservedAt", it) }
            series?.let { put("series", it) }
        }.toString()

    /** The same schedule with no reminder state (for a successor dose); the series is kept. */
    fun fresh(): ReminderSchedule = copy(remindersSent = 0, lastReminderAt = null, reservation = null, reservedAt = null)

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
                if (j.has("series")) j.getLong("series") else null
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

internal object MedicationDoses {
    const val KIND = "medication"
    const val RECORDED = "Recorded"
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
        authorize: () -> Unit = {}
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
                MonitoringRecorder.recordInTransaction(database, EventDeliveryPlan.forEvent(event, AuthorizedDesignees.none(ownerId)))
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
internal class MedicationRepository(private val database: PhmsDatabase, private val session: SessionBinding) {
    val userId: Long get() = session.userId
    private val dao = database.careDao()

    fun isSessionCurrent(): Boolean = session.isCurrent()

    fun newDosesDisplay(): SessionDisplay<List<CareRecord>> = SessionDisplay(session, emptyList())

    fun newTypesDisplay(): SessionDisplay<List<MedicineTypeOption>> = SessionDisplay(session, emptyList())

    fun observeDoses(): Flow<SessionSnapshot<List<CareRecord>>> = session.observe(dao.observe(userId, MedicationDoses.KIND))

    fun observeMedicineTypes(): Flow<SessionSnapshot<List<MedicineTypeOption>>> = session.observe(database.medicineTypeDao().observeAvailable(userId))

    /** Saves a new scheduled dose for this account; returns it with its id. */
    suspend fun addDose(name: String, schedule: ReminderSchedule, firstAt: Long): CareRecord = authorizedWrite {
        require(name.isNotBlank() && firstAt > 0) { "Invalid dose" }
        val record = CareRecord(userId = userId, kind = MedicationDoses.KIND, title = name.trim(), details = schedule.encode(),
            status = MedicationDoses.RECORDED, created = firstAt)
        record.copy(id = dao.insert(record))
    }

    suspend fun markTaken(id: Long, nowMillis: Long): MedicationDoses.Finish = finish(id, MedicationDoses.TAKEN_SELF_REPORTED, nowMillis)

    suspend fun markMissed(id: Long, nowMillis: Long): MedicationDoses.Finish = finish(id, MedicationDoses.MISSED_SELF_REPORTED, nowMillis)

    private suspend fun finish(id: Long, status: String, nowMillis: Long): MedicationDoses.Finish {
        session.requireCurrent()
        return MedicationDoses.finish(database, id, userId, status, nowMillis) { session.requireCurrent() }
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
