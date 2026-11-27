package com.phms.app.monitoring

/**
 * **PHMS demo interactions v1**: a DEMONSTRATION fixture, not a medical reference.
 *
 * It holds exactly the four example entries the team's engineering contract lists for the
 * `drug_interactions` design (docs/engineering.md, §3.2), with the severities written there. They
 * are fixtures for demonstrating and testing MED-002 / MON-002, chosen by the team. They are not
 * clinically validated, carry no mechanism, dosage, advice or treatment instruction, and must never
 * be presented as a safety check. A pair this source does not list is "not listed in the PHMS
 * demonstration data", never "safe".
 *
 * The contract describes a Room `drug_interactions` table. This in-code source is a proposed
 * alternative that avoids a schema change; it does NOT implement that table (team decision pending).
 * The matching engine depends only on [InteractionSource], so a different source can replace this one.
 *
 * Vocabulary: the eight shared starter medicine names (`medicine_types`), which are exactly the
 * names in these entries. Any other name is [InteractionLookup.UnknownMedication].
 */
internal object DemoInteractionSource : InteractionSource {
    const val DISPLAY_NAME = "PHMS demo interactions v1"
    const val DISCLOSURE = "Demonstration data only. Not a medical reference and not a safety check."

    override val ref = InteractionSourceRef("phms-demo-interactions", "1")

    /** One fixture entry. [entryId] is opaque and stable; it is what Monitoring may persist. */
    class Entry(val entryId: String, val pair: DrugNamePair, val lifeThreatening: Boolean) {
        override fun toString(): String = "Entry($entryId, lifeThreatening=$lifeThreatening)" // No names.
    }

    private fun entry(id: String, a: String, b: String, lifeThreatening: Boolean) =
        Entry(id, checkNotNull(DrugNamePair.of(a, b)), lifeThreatening)

    /** The four entries of the engineering contract, unchanged. Ids must never be reused for other pairs. */
    val entries: List<Entry> = listOf(
        entry("pdi-1", "aspirin", "warfarin", lifeThreatening = true),
        entry("pdi-2", "nitroglycerin", "sildenafil", lifeThreatening = true),
        entry("pdi-3", "clarithromycin", "simvastatin", lifeThreatening = true),
        entry("pdi-4", "ibuprofen", "lisinopril", lifeThreatening = false)
    )

    /** The names this source knows (normalized). */
    val vocabulary: Set<DrugName> = entries.flatMap { listOf(it.pair.first, it.pair.second) }.toSet()

    private val byPair: Map<DrugNamePair, Entry> = entries.associateBy { it.pair }

    init {
        require(byPair.size == entries.size && entries.map { it.entryId }.toSet().size == entries.size) { "Duplicate demo entry" }
    }

    /** Display-only wording: names the dataset and its classification, nothing clinical. */
    private fun wording(entry: Entry): String =
        if (entry.lifeThreatening) "Listed as life-threatening in $DISPLAY_NAME. $DISCLOSURE"
        else "Listed as a moderate interaction in $DISPLAY_NAME. $DISCLOSURE"

    override fun check(pair: DrugNamePair): InteractionLookup {
        if (pair.first !in vocabulary || pair.second !in vocabulary) return InteractionLookup.UnknownMedication
        val entry = byPair[pair] ?: return InteractionLookup.NotListed
        return InteractionLookup.Listed(InteractionReport(pair, entry.entryId, entry.lifeThreatening, wording(entry)))
    }

    override fun lookup(pair: DrugNamePair): InteractionReport? = (check(pair) as? InteractionLookup.Listed)?.report

    override fun toString(): String = "DemoInteractionSource(${ref.sourceId}/${ref.version}, entries=${entries.size})"
}

/**
 * A source that cannot answer (for example, a future remote source while offline, or a missing
 * dataset). Every pair is [InteractionLookup.Unavailable]; nothing is ever reported as not listed.
 */
internal class UnavailableInteractionSource(override val ref: InteractionSourceRef) : InteractionSource {
    override fun check(pair: DrugNamePair): InteractionLookup = InteractionLookup.Unavailable
    override fun lookup(pair: DrugNamePair): InteractionReport? = null
}
