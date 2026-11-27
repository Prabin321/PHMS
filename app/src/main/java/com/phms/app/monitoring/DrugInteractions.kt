package com.phms.app.monitoring

import java.util.Locale

/*
 * MON-002 / MED-002 interaction matching abstraction. This file contains NO drug-interaction
 * data and makes no clinical judgement. A conflict exists only if an approved
 * [InteractionSource] reports one; which source is approved is a team decision.
 *
 * Names are used only to look a pair up in the source. They never reach a persistable
 * [MonitoringEvent], an event key, an exception message or a log: findings identify the pair by
 * persisted [MedicationId]s and the source's structured classification only.
 *
 * Name normalization below (trim, collapse whitespace, Locale.ROOT lowercase) is a Phase 1
 * proposal; the final rule must match how the approved source and Medication store names.
 */

/** A medicine name normalized for lookup. `toString` is redacted so names never reach logs. */
internal class DrugName private constructor(val normalized: String) : Comparable<DrugName> {
    override fun compareTo(other: DrugName): Int = normalized.compareTo(other.normalized)
    override fun equals(other: Any?): Boolean = other is DrugName && normalized == other.normalized
    override fun hashCode(): Int = normalized.hashCode()
    override fun toString(): String = "DrugName(redacted)"

    companion object {
        private val WHITESPACE = Regex("""\s+""")

        /** Null for a blank name. */
        fun of(raw: String): DrugName? {
            val normalized = raw.trim().replace(WHITESPACE, " ").lowercase(Locale.ROOT)
            return if (normalized.isEmpty()) null else DrugName(normalized)
        }
    }
}

/** An unordered pair of two different normalized names, for source lookup only. Redacted `toString`. */
internal class DrugNamePair private constructor(val first: DrugName, val second: DrugName) {
    override fun equals(other: Any?): Boolean = other is DrugNamePair && first == other.first && second == other.second
    override fun hashCode(): Int = 31 * first.hashCode() + second.hashCode()
    override fun toString(): String = "DrugNamePair(redacted)"

    companion object {
        /** Null if either name is blank or both normalize to the same medicine. */
        fun of(a: String, b: String): DrugNamePair? {
            val x = DrugName.of(a) ?: return null
            val y = DrugName.of(b) ?: return null
            if (x == y) return null
            return if (x < y) DrugNamePair(x, y) else DrugNamePair(y, x)
        }
    }
}

/**
 * What a source states about one name pair. [entryId] (a bounded token) and
 * [lifeThreateningPerSource] are structured and may be persisted; [wording] is the source's own
 * text, for display inside the signed-in app only, and is never put into an event.
 */
internal class InteractionReport(
    val pair: DrugNamePair,
    val entryId: String,
    val lifeThreateningPerSource: Boolean,
    val wording: String?
) {
    init {
        require(isToken(entryId)) { "Source entry id must be a bounded token" }
    }

    override fun toString(): String = "InteractionReport(entry=$entryId, lifeThreateningPerSource=$lifeThreateningPerSource)"
}

/** A team-approved interaction data source (implemented later). Must return only what the source states. */
internal interface InteractionSource {
    val ref: InteractionSourceRef

    /** The source's entry for [pair], or null if the source has none. */
    fun lookup(pair: DrugNamePair): InteractionReport?
}

/** A medication as known to Medication: its persisted id and its name (used for lookup only). */
internal class MedicationName(val id: MedicationId, val name: String) {
    override fun toString(): String = "MedicationName(id=${id.value})"
}

/** One source-reported conflict, identified by medication ids and a structured classification. */
internal class ConflictFinding(
    val pair: MedicationPair,
    val classification: AlertBasis.SourceClassification,
    /** The source's wording for in-app display only; never persisted in an event. */
    val wording: String?
) {
    /** The persistable MON-002 / MED-002 event: ids and classification only. */
    fun toEvent(userId: Long, trigger: ConflictTrigger, occurredAt: Long, detectedAt: Long) =
        MonitoringEvent.MedicationConflict(userId, trigger, pair, classification, occurredAt, detectedAt)

    override fun toString(): String = "ConflictFinding(pair=${pair.key}, classification=$classification)"
}

/** Finds source-reported conflicts between one medication and the user's other active medications. */
internal class InteractionMatcher(private val source: InteractionSource) {
    /**
     * Findings for [candidate] against each of [others], one per medication pair. Entries with
     * the candidate's own id, blank names or names equal to the candidate's are ignored, as are
     * repeated medication ids. Results are sorted numerically by (lower id, higher id).
     */
    fun conflicts(candidate: MedicationName, others: Collection<MedicationName>): List<ConflictFinding> =
        others.filter { it.id != candidate.id }
            .distinctBy { it.id }
            .mapNotNull { other ->
                val names = DrugNamePair.of(candidate.name, other.name) ?: return@mapNotNull null
                val report = source.lookup(names) ?: return@mapNotNull null
                require(report.pair == names) { "Source answered for a different pair" }
                ConflictFinding(
                    MedicationPair.of(candidate.id, other.id),
                    AlertBasis.SourceClassification(source.ref, report.entryId, report.lifeThreateningPerSource),
                    report.wording
                )
            }
            .sortedWith(compareBy({ it.pair.low.value }, { it.pair.high.value }))
}
