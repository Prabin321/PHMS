package com.phms.app.monitoring

import com.phms.app.vitals.VitalOutOfLimitEvent

/*
 * Monitoring domain (MON-001 to MON-004), Phase 1: pure Kotlin groundwork. No Android, Room,
 * session or teammate classes. Persistence (Room v10), WorkManager, notifications and
 * Communication delivery are NOT implemented; see docs/engineering.md, "Monitoring Phase 1".
 *
 * Persistable events contain only: the owner id, opaque record ids, timestamps, structured
 * source provenance and structured classifications. Never measured values, units, limits,
 * medicine names, interaction descriptions or any other free text.
 *
 * Ownership comes from persisted records (userId), never from the interactive SessionManager.
 */

/** What kind of Monitoring alert an event raises. */
internal enum class AlertType(val code: String) {
    /** MON-004: a saved vital-sign reading was outside the limits in force. */
    VITAL_OUT_OF_LIMIT("VITAL_OUT_OF_LIMIT"),

    /** MON-003 / MED-005: a scheduled dose was recorded as missed. */
    MISSED_DOSE("MISSED_DOSE"),

    /** MON-002 / MED-002: an approved interaction source reports a conflict between two medications. */
    MEDICATION_CONFLICT("MEDICATION_CONFLICT");

    companion object {
        fun fromCode(code: String): AlertType? = entries.firstOrNull { it.code == code }
    }
}

/** A bounded, structured token (letters, digits, '.', '_', '-'), never free text. */
private val TOKEN = Regex("""^[A-Za-z0-9._-]{1,64}$""")

internal fun isToken(value: String): Boolean = TOKEN.matches(value)

/** Identifies an interaction data source and version, as bounded tokens (for example `demo-table` / `2026-11`). */
internal data class InteractionSourceRef(val sourceId: String, val version: String) {
    init {
        require(isToken(sourceId) && isToken(version)) { "Interaction source must be identified by bounded tokens" }
    }
}

/**
 * Why PHMS raised the alert. Every basis is a mechanical engineering fact (a comparison, a
 * recorded status, or a classification reported by a named source), never a clinical
 * conclusion made by PHMS.
 */
internal sealed interface AlertBasis {
    /** The reading was outside the limits configured in the app (demonstration defaults or user limits). */
    data object ConfiguredLimitExceeded : AlertBasis

    /** The dose's recorded status is MISSED (the status transition is owned by Medication). */
    data object DoseRecordedMissed : AlertBasis

    /**
     * A source's structured classification of a pair: which source, which entry of that source
     * ([entryId], a bounded token), and whether that source classifies the pair as
     * life-threatening. The source's wording is not part of the event.
     */
    data class SourceClassification(
        val source: InteractionSourceRef,
        val entryId: String,
        val lifeThreateningPerSource: Boolean
    ) : AlertBasis {
        init {
            require(isToken(entryId)) { "Source entry id must be a bounded token" }
        }
    }
}

/**
 * Engineering delivery priority, **not** a clinical severity. [URGENT] only means "deliver
 * promptly" (MON-002 "immediate alert"), used solely when the source classifies the pair as
 * life-threatening; [ATTENTION] covers everything else.
 */
internal enum class AlertUrgency { ATTENTION, URGENT }

/**
 * Stable identity of one Monitoring event (deduplication of *events*). Delivery identity is
 * separate ([DeliveryIdentity]).
 */
internal data class EventIdentity(val userId: Long, val key: String) {
    init {
        require(userId > 0) { "Invalid owner" }
        require(key.isNotBlank()) { "Invalid event key" }
    }
}

/**
 * Opaque, stable id of a persisted Medication record, supplied by the Medication module (Mark).
 * It must be the record's stored primary key (or another persisted stable id), never a value
 * regenerated for each check, and never derived from the medicine's name.
 */
@JvmInline
internal value class MedicationId(val value: Long) {
    init {
        require(value > 0) { "Invalid medication id" }
    }
}

/** An unordered pair of two different medications, canonically ordered by id. */
internal class MedicationPair private constructor(val low: MedicationId, val high: MedicationId) {
    /** Unambiguous: two decimal ids separated by '-', lower first. */
    val key: String get() = "${low.value}-${high.value}"

    override fun equals(other: Any?): Boolean = other is MedicationPair && low == other.low && high == other.high
    override fun hashCode(): Int = 31 * low.hashCode() + high.hashCode()
    override fun toString(): String = "MedicationPair($key)"

    companion object {
        fun of(a: MedicationId, b: MedicationId): MedicationPair {
            require(a != b) { "A medication cannot conflict with itself" }
            return if (a.value < b.value) MedicationPair(a, b) else MedicationPair(b, a)
        }
    }
}

/** When a conflict check happened: at a dose (MON-002) or when a medication was scheduled (MED-002). */
internal sealed interface ConflictTrigger {
    /** The trigger part of an event key, independent of the pair part. */
    val key: String

    data class AtDoseTime(val doseEventId: Long) : ConflictTrigger {
        init {
            require(doseEventId > 0) { "Invalid dose id" }
        }

        override val key get() = "dose:$doseEventId"
    }

    data class AtScheduling(val medicationId: MedicationId) : ConflictTrigger {
        override val key get() = "schedule:${medicationId.value}"
    }
}

/** Deterministic, versioned event keys built only from opaque ids. The owner is part of [EventIdentity]. */
internal object EventKeys {
    private const val VERSION = "v1"

    fun vitalOutOfLimit(readingId: Long, revision: Long): String {
        require(readingId > 0) { "Invalid reading id" }
        require(revision >= 0) { "Invalid revision" }
        return "$VERSION:vital:$readingId:r$revision"
    }

    fun missedDose(doseEventId: Long): String {
        require(doseEventId > 0) { "Invalid dose id" }
        return "$VERSION:missed-dose:$doseEventId"
    }

    /** `v1:conflict:{trigger}:pair:{low}-{high}`; trigger and pair are separate, both numeric. */
    fun conflict(trigger: ConflictTrigger, pair: MedicationPair): String = "$VERSION:conflict:${trigger.key}:pair:${pair.key}"
}

/**
 * One Monitoring event. Two times are kept apart:
 * - [occurredAt]: when the underlying thing happened (reading time, dose time, scheduling time).
 *   Any signed epoch-millisecond value is valid, including 0 and negative values (Vital Signs
 *   accepts readings back to 1900).
 * - [detectedAt]: when PHMS created this event; must be a positive epoch-millisecond value.
 */
internal sealed interface MonitoringEvent {
    val userId: Long
    val type: AlertType
    val basis: AlertBasis
    val urgency: AlertUrgency
    val occurredAt: Long
    val detectedAt: Long
    val identity: EventIdentity

    /** MON-004. Identity is (owner, reading, revision): each committed revision is a separate event. */
    data class VitalOutOfLimit(
        override val userId: Long,
        val readingId: Long,
        val revision: Long,
        val vitalTypeCode: String,
        override val occurredAt: Long,
        override val detectedAt: Long
    ) : MonitoringEvent {
        init {
            requireOwnerAndDetection(userId, detectedAt)
            require(isToken(vitalTypeCode)) { "Invalid vital type code" }
            EventKeys.vitalOutOfLimit(readingId, revision) // Validates the reading id and revision.
        }

        override val type get() = AlertType.VITAL_OUT_OF_LIMIT
        override val basis: AlertBasis get() = AlertBasis.ConfiguredLimitExceeded
        override val urgency get() = AlertUrgency.ATTENTION
        override val identity get() = EventIdentity(userId, EventKeys.vitalOutOfLimit(readingId, revision))

        companion object {
            /** From the existing Vital Signs handoff event; drops the measured values, unit and limits. */
            fun from(event: VitalOutOfLimitEvent, detectedAt: Long) = VitalOutOfLimit(
                userId = event.userId, readingId = event.readingId, revision = event.revision,
                vitalTypeCode = event.type.code, occurredAt = event.recordedAt, detectedAt = detectedAt
            )
        }
    }

    /** MON-003. Identity is (owner, dose): a dose can be missed only once. */
    data class MissedDose(
        override val userId: Long,
        val doseEventId: Long,
        override val occurredAt: Long,
        override val detectedAt: Long
    ) : MonitoringEvent {
        init {
            requireOwnerAndDetection(userId, detectedAt)
            EventKeys.missedDose(doseEventId) // Validates the dose id.
        }

        override val type get() = AlertType.MISSED_DOSE
        override val basis: AlertBasis get() = AlertBasis.DoseRecordedMissed
        override val urgency get() = AlertUrgency.ATTENTION
        override val identity get() = EventIdentity(userId, EventKeys.missedDose(doseEventId))
    }

    /**
     * MON-002 / MED-002. Identity is (owner, trigger, unordered medication pair). Urgency is
     * URGENT only when the source itself classifies the pair as life-threatening.
     */
    data class MedicationConflict(
        override val userId: Long,
        val trigger: ConflictTrigger,
        val pair: MedicationPair,
        val classification: AlertBasis.SourceClassification,
        override val occurredAt: Long,
        override val detectedAt: Long
    ) : MonitoringEvent {
        init {
            requireOwnerAndDetection(userId, detectedAt)
        }

        override val type get() = AlertType.MEDICATION_CONFLICT
        override val basis: AlertBasis get() = classification
        override val urgency get() = if (classification.lifeThreateningPerSource) AlertUrgency.URGENT else AlertUrgency.ATTENTION
        override val identity get() = EventIdentity(userId, EventKeys.conflict(trigger, pair))
    }
}

private fun requireOwnerAndDetection(userId: Long, detectedAt: Long) {
    require(userId > 0) { "Invalid owner" }
    require(detectedAt > 0) { "Invalid detection time" }
}
