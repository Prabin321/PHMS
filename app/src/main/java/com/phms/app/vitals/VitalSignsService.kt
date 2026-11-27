package com.phms.app.vitals

import android.database.sqlite.SQLiteException
import com.phms.app.data.VitalLimitEntity
import com.phms.app.data.VitalSignEntity
import com.phms.app.data.VitalSignsRepository
import com.phms.app.monitoring.Mon004Recording
import java.time.Instant
import java.time.ZoneId
import kotlinx.coroutines.CancellationException

/**
 * Post-commit notice that a reading entered the out-of-limit state (VIT-004). The MON-004 alert
 * itself is already durable: it is recorded inside the reading's transaction
 * ([com.phms.app.monitoring.Mon004Recording], proposed Room v10). This callback runs only after
 * that transaction has committed and is only a wake-up for the delivery worker
 * (`MonitoringWork.wakeUpHandoff`); losing it never loses an alert, because periodic work recovers.
 * It must not throw and must not pass the event's contents anywhere.
 */
internal fun interface VitalAlertHandoff {
    fun onOutOfLimit(event: VitalOutOfLimitEvent)

    companion object {
        /** No wake-up (tests, previews): pending deliveries wait in the database for the periodic run. */
        val NoDeliveryWorker = VitalAlertHandoff { }
    }
}

/**
 * One out-of-limit transition of one committed reading. ([readingId], [revision]) is stable:
 * [revision] is the reading's committed `updatedAt` (0 for a new reading).
 */
internal data class VitalOutOfLimitEvent(
    val userId: Long,
    val readingId: Long,
    val revision: Long,
    val type: VitalType,
    val value1: Double,
    val value2: Double?,
    val unit: String,
    val recordedAt: Long,
    val limits: VitalLimits
)

/** Limits in force for one type: the user's saved row, or the documented default. */
internal data class EffectiveLimits(val type: VitalType, val limits: VitalLimits, val customized: Boolean)

internal sealed interface VitalSaveResult {
    data class Saved(
        val readingId: Long,
        val outOfLimit: Boolean,
        val limits: VitalLimits,
        val reading: ValidReading
    ) : VitalSaveResult
    data class Invalid(val errors: VitalReadingErrors) : VitalSaveResult
    /** The reading does not exist for this account (or was never this account's). */
    data object NotFound : VitalSaveResult
    /** The reading was changed (for example on another screen) after this edit form was loaded. */
    data object Conflict : VitalSaveResult
    /** The session ended or changed before the final in-transaction check; nothing was saved. */
    data object SessionEnded : VitalSaveResult
    /** Storage failed; nothing was saved. */
    data object Failed : VitalSaveResult
}

internal sealed interface VitalLimitsSaveResult {
    data object Saved : VitalLimitsSaveResult
    data class Invalid(val errors: VitalLimitErrors) : VitalLimitsSaveResult
    data object SessionEnded : VitalLimitsSaveResult
    data object Failed : VitalLimitsSaveResult
}

/**
 * A saved reading prepared for VIT-003: the baseline an edit is compared against. [input] holds
 * its date and time as shown in [zoneId] when loaded; [recordedAt] is the exact stored instant;
 * [version] is its `updatedAt` when loaded.
 */
internal data class EditableReading(
    val id: Long,
    val input: VitalReadingInput,
    val version: Long,
    val recordedAt: Long,
    val zoneId: String
) {
    /**
     * True if [entry] still shows this baseline's date and time (whatever the zone is now) and
     * no different fall-back occurrence was chosen. Then the exact stored instant is kept.
     */
    fun timestampUnchanged(entry: VitalReadingInput): Boolean =
        entry.date.trim() == input.date && entry.time.trim() == input.time &&
            (entry.occurrence == null || entry.occurrence == input.occurrence)
}

internal sealed interface VitalEditLoad {
    data class Loaded(val reading: EditableReading) : VitalEditLoad
    /** Missing, or another account's id: indistinguishable on purpose. */
    data object NotFound : VitalEditLoad
    data object SessionEnded : VitalEditLoad
    /** Storage failed while reading; nothing is shown and the user can retry. */
    data object Failed : VitalEditLoad
}

/**
 * The Vital Signs feature for one signed-in session: VIT-002 validation, VIT-004 limit checks
 * and the MON-004 handoff around [VitalSignsRepository] (which enforces ownership and session).
 *
 * Consistency: record and edit each read the limits in force (and, for edits, the existing
 * reading) and write in **one** Room transaction ([VitalSignsRepository.inTransaction]). Room
 * serializes write transactions, so a limit change or another edit either completes before (and
 * is used) or after (and does not affect) that decision, and an in→out transition is decided
 * exactly once per committed change.
 *
 * Session: the authorization point is the final session check inside that transaction. A save
 * rejected there returns [VitalSaveResult.SessionEnded] and nothing is saved; a save that passed
 * it commits even if logout follows immediately (and the ended session can no longer show it).
 *
 * Limit policy (inclusive bounds; blood pressure out if either component is out; saved
 * `outOfLimit` is the result at save time and is not rewritten when limits change) is
 * documented in docs/engineering.md.
 */
internal class VitalSignsService(
    val repository: VitalSignsRepository,
    private val handoff: VitalAlertHandoff,
    private val nowMillis: () -> Long = System::currentTimeMillis,
    private val zone: () -> ZoneId = ZoneId::systemDefault
) {
    fun now(): Long = nowMillis()

    fun zoneId(): ZoneId = zone()

    suspend fun effectiveLimits(type: VitalType): EffectiveLimits =
        effective(type, repository.limitsFor(type.code))

    /** VIT-001 with VIT-002 and VIT-004. */
    suspend fun record(input: VitalReadingInput): VitalSaveResult = guarded {
        when (val validation = VitalValidator.validateReading(input, nowMillis(), zone())) {
            is VitalValidation.Invalid -> VitalSaveResult.Invalid(validation.errors)
            is VitalValidation.Valid -> {
                val reading = validation.reading
                val saved = repository.inTransaction {
                    val limits = effective(reading.type, limits(reading.type.code)).limits
                    val out = VitalLimitChecker.isOutOfLimit(reading.type, reading.value1, reading.value2, limits)
                    val id = insert(
                        VitalSignEntity(
                            userId = repository.userId, type = reading.type.code, value1 = reading.value1,
                            value2 = reading.value2, unit = reading.unit, recordedAt = reading.recordedAt,
                            updatedAt = 0, outOfLimit = out
                        )
                    )
                    val result = VitalSaveResult.Saved(id, out, limits, reading)
                    // MON-004: durable alert in this same transaction (rolls back with the reading).
                    if (out) Mon004Recording.recordInTransaction(monitoring, outOfLimitEvent(result, revision = 0), nowMillis())
                    result
                }
                if (saved.outOfLimit) notify(saved, revision = 0)
                saved
            }
        }
    }

    /** VIT-003 prefill, through a session-checked owner-scoped read. */
    suspend fun loadForEdit(readingId: Long): VitalEditLoad = try {
        val reading = repository.findReading(readingId)
        if (reading == null) VitalEditLoad.NotFound
        else {
            val zone = zone()
            VitalEditLoad.Loaded(EditableReading(reading.id, reading.toInput(zone), reading.updatedAt, reading.recordedAt, zone.id))
        }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: IllegalStateException) {
        VitalEditLoad.SessionEnded
    } catch (_: SQLiteException) {
        VitalEditLoad.Failed
    }

    /**
     * VIT-003 against the [baseline] the form was loaded from. The type and owner never change. If
     * the stored reading's revision or instant differs from the baseline, it was changed meanwhile
     * and nothing is overwritten ([VitalSaveResult.Conflict]). If the date and time fields still
     * show the baseline's values, the exact stored instant is kept, even if the device time zone
     * changed since loading. Changed fields are interpreted in the current zone.
     */
    suspend fun edit(readingId: Long, input: VitalReadingInput, baseline: EditableReading): VitalSaveResult = guarded {
        val outcome = repository.inTransaction {
            val existing = reading(readingId) ?: return@inTransaction Edit.Done(VitalSaveResult.NotFound)
            if (baseline.id != readingId || existing.updatedAt != baseline.version || existing.recordedAt != baseline.recordedAt) {
                return@inTransaction Edit.Done(VitalSaveResult.Conflict)
            }
            if (input.typeCode != existing.type) {
                return@inTransaction Edit.Done(
                    VitalSaveResult.Invalid(VitalReadingErrors(type = "The type of a saved reading cannot change"))
                )
            }
            val validation = VitalValidator.validateReading(
                input, nowMillis(), zone(), keepInstant = existing.recordedAt.takeIf { baseline.timestampUnchanged(input) }
            )
            when (validation) {
                is VitalValidation.Invalid -> Edit.Done(VitalSaveResult.Invalid(validation.errors))
                is VitalValidation.Valid -> {
                    val reading = validation.reading
                    val limits = effective(reading.type, limits(reading.type.code)).limits
                    val out = VitalLimitChecker.isOutOfLimit(reading.type, reading.value1, reading.value2, limits)
                    // Strictly increasing, so every committed edit has a new revision.
                    val revision = maxOf(nowMillis(), existing.updatedAt + 1)
                    if (!update(readingId, reading.value1, reading.value2, reading.unit, reading.recordedAt, revision, out)) {
                        Edit.Done(VitalSaveResult.NotFound)
                    } else {
                        val result = VitalSaveResult.Saved(readingId, out, limits, reading)
                        val entersOutOfLimit = out && !existing.outOfLimit
                        // MON-004: only an in→out transition records an alert, in this same transaction.
                        if (entersOutOfLimit) {
                            Mon004Recording.recordInTransaction(monitoring, outOfLimitEvent(result, revision), nowMillis())
                        }
                        Edit.Changed(result, revision, entersOutOfLimit)
                    }
                }
            }
        }
        if (outcome is Edit.Changed && outcome.entersOutOfLimit) notify(outcome.result, outcome.revision)
        outcome.result
    }

    private sealed interface Edit {
        val result: VitalSaveResult
        data class Done(override val result: VitalSaveResult) : Edit
        data class Changed(
            override val result: VitalSaveResult.Saved,
            val revision: Long,
            val entersOutOfLimit: Boolean
        ) : Edit
    }

    /** VIT-004: customize limits. */
    suspend fun saveLimits(input: VitalLimitsInput): VitalLimitsSaveResult = guardedLimits {
        when (val validation = VitalValidator.validateLimits(input)) {
            is VitalLimitsValidation.Invalid -> VitalLimitsSaveResult.Invalid(validation.errors)
            is VitalLimitsValidation.Valid -> {
                val limits = validation.limits
                repository.saveLimits(
                    VitalLimitEntity(
                        userId = repository.userId, type = validation.type.code,
                        min1 = limits.first.min, max1 = limits.first.max,
                        min2 = limits.second?.min, max2 = limits.second?.max
                    )
                )
                VitalLimitsSaveResult.Saved
            }
        }
    }

    /** VIT-004: return to the documented defaults for [type]. */
    suspend fun resetLimits(type: VitalType): VitalLimitsSaveResult = guardedLimits {
        repository.resetLimits(type.code)
        VitalLimitsSaveResult.Saved
    }

    private fun effective(type: VitalType, stored: VitalLimitEntity?): EffectiveLimits =
        if (stored == null) EffectiveLimits(type, type.defaultLimits, customized = false)
        else EffectiveLimits(type, stored.toLimits(type), customized = true)

    private fun outOfLimitEvent(saved: VitalSaveResult.Saved, revision: Long): VitalOutOfLimitEvent {
        val reading = saved.reading
        return VitalOutOfLimitEvent(
            repository.userId, saved.readingId, revision, reading.type, reading.value1, reading.value2,
            reading.unit, reading.recordedAt, saved.limits
        )
    }

    /** Post-commit wake-up only; the alert is already committed with the reading. */
    private fun notify(saved: VitalSaveResult.Saved, revision: Long) {
        try {
            handoff.onOutOfLimit(outOfLimitEvent(saved, revision))
        } catch (_: RuntimeException) {
            // The reading and its alert are committed; a wake-up failure must not undo or hide them.
        }
    }

    private suspend fun guarded(block: suspend () -> VitalSaveResult): VitalSaveResult = try {
        block()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: IllegalStateException) {
        VitalSaveResult.SessionEnded
    } catch (_: SQLiteException) {
        VitalSaveResult.Failed
    } catch (_: com.phms.app.monitoring.MonitoringStorageUnavailable) {
        VitalSaveResult.Failed // Designee lookup failed inside the reading's transaction: nothing was saved.
    }

    private suspend fun guardedLimits(block: suspend () -> VitalLimitsSaveResult): VitalLimitsSaveResult = try {
        block()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: IllegalStateException) {
        VitalLimitsSaveResult.SessionEnded
    } catch (_: SQLiteException) {
        VitalLimitsSaveResult.Failed
    }
}

/** A stored row as limits. A blood-pressure row missing its diastolic pair uses the default pair. */
internal fun VitalLimitEntity.toLimits(type: VitalType): VitalLimits {
    val low = min2
    val high = max2
    val second = when {
        !type.hasSecondValue -> null
        low != null && high != null -> VitalRange(low, high)
        else -> type.defaultSecond
    }
    return VitalLimits(VitalRange(min1, max1), second)
}

/** Limits in force for each type from the account's saved rows (missing types use defaults). */
internal fun effectiveLimits(saved: List<VitalLimitEntity>): List<EffectiveLimits> = VitalType.entries.map { type ->
    val row = saved.firstOrNull { it.type == type.code }
    if (row == null) EffectiveLimits(type, type.defaultLimits, customized = false)
    else EffectiveLimits(type, row.toLimits(type), customized = true)
}

/** The stored reading as form text in [zone], with the occurrence of its exact instant bound to that zone. */
internal fun VitalSignEntity.toInput(zone: ZoneId): VitalReadingInput {
    val at = Instant.ofEpochMilli(recordedAt).atZone(zone)
    val date = at.toLocalDate().format(VitalValidator.DATE)
    val time = at.toLocalTime().format(VitalValidator.TIME)
    return VitalReadingInput(
        typeCode = type,
        value1 = VitalValidator.format(value1),
        value2 = value2?.let(VitalValidator::format).orEmpty(),
        unit = unit,
        date = date,
        time = time,
        occurrence = LocalOccurrence(date, time, zone.id, at.offset.totalSeconds)
    )
}
