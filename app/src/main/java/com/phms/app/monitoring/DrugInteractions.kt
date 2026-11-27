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

/**
 * The full answer of a source for one name pair. Only [Listed] says anything about an interaction;
 * none of the others means "safe": [NotListed] means the source has no entry for two medicines it
 * knows, [UnknownMedication] that it does not know at least one of them, and [Unavailable] that
 * it could not answer at all.
 */
internal sealed interface InteractionLookup {
    data class Listed(val report: InteractionReport) : InteractionLookup
    data object NotListed : InteractionLookup
    data object UnknownMedication : InteractionLookup
    data object Unavailable : InteractionLookup
}

/** A team-approved interaction data source. Must return only what the source states. */
internal interface InteractionSource {
    val ref: InteractionSourceRef

    /** The source's entry for [pair], or null if the source has none (or cannot answer; use [check]). */
    fun lookup(pair: DrugNamePair): InteractionReport?

    /**
     * The source's full answer for [pair]. The default suits a source that knows every name and is
     * always available; sources that can be incomplete or unavailable override it.
     */
    fun check(pair: DrugNamePair): InteractionLookup = lookup(pair)?.let { InteractionLookup.Listed(it) } ?: InteractionLookup.NotListed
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

/**
 * The result of comparing one medication with the owner's other active medications. It records
 * what could NOT be checked as well as what was found, so an incomplete check is never mistaken
 * for "no interaction". Lists hold medication ids only (never names) and are sorted by id.
 */
internal class InteractionCheck(
    val source: InteractionSourceRef,
    /** Source-listed interactions, sorted by (lower id, higher id). */
    val findings: List<ConflictFinding>,
    /** Pairs the source knows both medicines of and has no entry for (not "safe"). */
    val notListed: List<MedicationId>,
    /** The source does not know one of the two medicines (or a name is blank): not checked. */
    val unknown: List<MedicationId>,
    /** The same medicine name in another series: not an interaction pair, reported separately. */
    val sameName: List<MedicationId>,
    /** The source could not answer for these pairs. */
    val unavailable: List<MedicationId>
) {
    /**
     * Precedence, highest first: [UNAVAILABLE] (the check is incomplete, whatever else was found),
     * then [LIFE_THREATENING_LISTED], [LISTED], [INCOMPLETE] and [NONE_LISTED]. Findings obtained
     * before an unavailable answer are kept in [findings] and shown; they never make an incomplete
     * check usable.
     */
    enum class Outcome {
        /** The source could not answer for at least one pair; the check is incomplete. */
        UNAVAILABLE,
        /** At least one pair is listed by the source as life-threatening. */
        LIFE_THREATENING_LISTED,
        /** At least one pair is listed, none as life-threatening. */
        LISTED,
        /** Nothing listed, but at least one medicine is unknown to the source; not fully checked. */
        INCOMPLETE,
        /** Every pair was checked and none is listed in this source. Not a statement of safety. */
        NONE_LISTED
    }

    val lifeThreatening: List<ConflictFinding> get() = findings.filter { it.classification.lifeThreateningPerSource }

    val outcome: Outcome
        get() = when {
            unavailable.isNotEmpty() -> Outcome.UNAVAILABLE
            lifeThreatening.isNotEmpty() -> Outcome.LIFE_THREATENING_LISTED
            findings.isNotEmpty() -> Outcome.LISTED
            unknown.isNotEmpty() -> Outcome.INCOMPLETE
            else -> Outcome.NONE_LISTED
        }

    override fun toString(): String =
        "InteractionCheck(outcome=$outcome, findings=${findings.size}, notListed=${notListed.size}, unknown=${unknown.size}, " +
            "sameName=${sameName.size}, unavailable=${unavailable.size})"
}

/** Finds source-reported conflicts between one medication and the user's other active medications. */
internal class InteractionMatcher(private val source: InteractionSource) {
    /**
     * Compares [candidate] with each of [others], one result per other medication id. The
     * candidate's own id and repeated ids are ignored. The source answers each name pair; see
     * [InteractionCheck] for how unlisted, unknown and unavailable answers are kept apart.
     */
    fun check(candidate: MedicationName, others: Collection<MedicationName>): InteractionCheck {
        val findings = mutableListOf<ConflictFinding>()
        val notListed = mutableListOf<MedicationId>()
        val unknown = mutableListOf<MedicationId>()
        val sameName = mutableListOf<MedicationId>()
        val unavailable = mutableListOf<MedicationId>()
        for (other in others.filter { it.id != candidate.id }.distinctBy { it.id }) {
            val a = DrugName.of(candidate.name)
            val b = DrugName.of(other.name)
            if (a == null || b == null) { unknown += other.id; continue }
            if (a == b) { sameName += other.id; continue }
            val names = checkNotNull(DrugNamePair.of(candidate.name, other.name))
            when (val answer = source.check(names)) {
                is InteractionLookup.Listed -> {
                    require(answer.report.pair == names) { "Source answered for a different pair" }
                    findings += ConflictFinding(
                        MedicationPair.of(candidate.id, other.id),
                        AlertBasis.SourceClassification(source.ref, answer.report.entryId, answer.report.lifeThreateningPerSource),
                        answer.report.wording
                    )
                }
                InteractionLookup.NotListed -> notListed += other.id
                InteractionLookup.UnknownMedication -> unknown += other.id
                InteractionLookup.Unavailable -> unavailable += other.id
            }
        }
        val byId = compareBy<MedicationId> { it.value }
        return InteractionCheck(
            source.ref,
            findings.sortedWith(compareBy({ it.pair.low.value }, { it.pair.high.value })),
            notListed.sortedWith(byId), unknown.sortedWith(byId), sameName.sortedWith(byId), unavailable.sortedWith(byId)
        )
    }

    /**
     * Only the listed findings of [check] (sorted by (lower id, higher id)). It says nothing about
     * pairs that were not listed, unknown or unavailable; callers that decide anything must use [check].
     */
    fun conflicts(candidate: MedicationName, others: Collection<MedicationName>): List<ConflictFinding> =
        check(candidate, others).findings
}
