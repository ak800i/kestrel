package dev.kestrel.customization.store

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** Who made an entry (spec 22.8.3): the learning loop, or the owner; by a fixed word. */
@Serializable
enum class Provenance {
    @SerialName("learned")
    LEARNED,

    @SerialName("owner")
    OWNER,
}

/**
 * One of 1.1.0's route notes as the conversion read it (spec 22.5.6; plan 8E), kept whole with the line that it became or
 * joined, so that the conversion loses nothing: the note's [version], [language], [proposals], [failedRuns] (its strikes, stored as `strikes`) and [created].
 * toString prints only counts.
 */
@Serializable
class ConvertedNote(
    val version: String?,
    val language: String?,
    val proposals: Int,
    @SerialName("strikes") val failedRuns: Int,
    val created: Long,
) {
    override fun toString(): String = "ConvertedNote(proposals=$proposals, failedRuns=$failedRuns)"
}

/**
 * The usage of one line of an item (spec 22.3.2 and 22.8.3; plan 8E), in `customization_usage` by a random id of its own:
 * its [item], the fingerprint of its [line] ([EntryRows.lineFingerprint]), its [provenance], how many verified tasks
 * proposed it ([proposals]), how many failed runs it was used in ([failedRuns], the converted notes' strikes), and the
 * converted notes that it holds ([converted]), each as 1.1.0 kept it. The file holds no ids, so it stays plain Markdown.
 * Its first five fields have no default, so that no other usage row reads as one.
 */
@Serializable
class EntryUsage(
    val item: String,
    val line: String,
    val provenance: Provenance,
    val proposals: Int,
    val failedRuns: Int,
    val converted: List<ConvertedNote> = emptyList(),
) {
    override fun toString(): String = "EntryUsage(provenance=$provenance, proposals=$proposals, failedRuns=$failedRuns, converted=${converted.size})"
}

/**
 * The lines' usage rows of a store's transaction (plan 8E): found among the usage rows by their payloads, kept for each
 * line that a new revision still holds ([carry]), and gone with their item ([dropItem]). Plan 8H maps a changed line to
 * its old row by the line diff.
 */
object EntryRows {
    /** Every line's usage row, by its id. */
    fun of(tables: CustomizationTables): Map<String, EntryUsage> =
        tables.usages().mapNotNull { row -> row.payload?.let(RowCodec::entry)?.let { row.id to it } }.toMap()

    fun put(tables: CustomizationTables, id: String, usage: EntryUsage) = tables.putUsage(UsageRow(id, RowCodec.entryPayload(usage)))

    /** The fingerprint of a line as a file holds it, its spaces at both ends left out. */
    fun lineFingerprint(line: String): String = Fingerprint.of(line.trim().encodeToByteArray())

    /** Keeps [item]'s rows whose line [text] still holds, and deletes the others. */
    fun carry(tables: CustomizationTables, item: String, text: String?) {
        val held = text?.lines()?.map(::lineFingerprint)?.toSet().orEmpty()
        for ((id, usage) in of(tables)) if (usage.item == item && usage.line !in held) tables.deleteUsage(id)
    }

    /** Deletes the rows of [item], which the store let go. */
    fun dropItem(tables: CustomizationTables, item: String) {
        for ((id, usage) in of(tables)) if (usage.item == item) tables.deleteUsage(id)
    }
}
