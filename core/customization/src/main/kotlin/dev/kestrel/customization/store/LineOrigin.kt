package dev.kestrel.customization.store

/**
 * Whose idea each line of a committed revision is (spec 22.8.3; plan 8H, "Changes to the design" 4), which every commit
 * gives ([StoreWrite.commit]) and [UseRows.follow] reads: a new or changed line takes its seed's provenance, else the
 * commit's [default]; a line that a seed names also takes the seed's first counts. Learned is what the learning loop
 * proposed without the owner asking; the owner's is everything else.
 */
sealed interface LineOrigin {
    /** The provenance of a new or changed line without a seed. */
    val default: Provenance

    /** The seeds by the line that they give, in the one form that [ItemLines] reads the line in. */
    val seeds: Map<String, LineSeed>

    /** Every line of the commit has [provenance], with no seed. */
    data class All(val provenance: Provenance) : LineOrigin {
        override val default: Provenance get() = provenance
        override val seeds: Map<String, LineSeed> get() = emptyMap()
    }

    /** The lines that [seeds] names have their seed's provenance and first counts; every other new or changed line [default]. toString prints counts. */
    data class ByLine(override val default: Provenance, override val seeds: Map<String, LineSeed>) : LineOrigin {
        override fun toString(): String = "ByLine(default=$default, seeds=${seeds.size})"
    }

    companion object {
        /** A commit whose every line is the owner's: his editor, an approval, an undo, Kestrel's revision that he asked for. */
        val OWNER: LineOrigin = All(Provenance.OWNER)
    }
}

/**
 * One written line's [provenance] and first counts (plan 8H, "Changes to the design" 4): the verified tasks that proposed
 * it ([proposals]), its failed runs ([strikes]) and the converted notes that it holds ([converted]); the counts join the
 * line's row, a new one or the one that it keeps. toString prints only kinds and counts.
 */
class LineSeed(
    val provenance: Provenance,
    val proposals: Int = 0,
    val strikes: Int = 0,
    val converted: List<ConvertedNote> = emptyList(),
) {
    /** Whether the seed holds counts or notes, which a line keeps in a row even when it is the owner's. */
    val counts: Boolean get() = proposals != 0 || strikes != 0 || converted.isNotEmpty()

    override fun toString(): String = "LineSeed(provenance=$provenance, proposals=$proposals, strikes=$strikes, converted=${converted.size})"
}
