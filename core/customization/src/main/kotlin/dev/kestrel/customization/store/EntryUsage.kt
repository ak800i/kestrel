package dev.kestrel.customization.store

import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonNames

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
 * The wall [time] and the count of verified [tasks] at a unit's last successful use, or at its creation or its first
 * stamp (spec 22.8.2; plan 8H, decision 10), from which expiry counts 60 days and 20 verified tasks. So a stamp is a
 * successful use's only when its unit has uses: [ItemUsage.lastUse] holds that rule. toString prints only the count.
 */
@Serializable
class UseStamp(val time: Long, val tasks: Long) {
    override fun toString(): String = "UseStamp(tasks=$tasks)"
}

/**
 * The usage of one line of an item (spec 22.3.2 and 22.8.3; plans 8E and 8H), in `customization_usage` by a random id of
 * its own, which is the line's stable id: its [item], the fingerprint of its [line] ([UseRows.lineFingerprint]), its
 * [provenance], how many verified tasks proposed it ([proposals]), its failed runs since its last successful use
 * ([failedRuns], stored as `strikes`, as the converted notes' are), the converted notes that it holds ([converted]),
 * each as 1.1.0 kept it, its successful [uses] and its [since] stamp. The file holds no ids, so it stays plain Markdown.
 * Its first five fields have no default, so that no other usage row reads as one; a row of plan 8E, without [uses] and
 * [since] and with its failed runs as `failedRuns`, reads as no uses and not stamped, as it was meant.
 */
@OptIn(ExperimentalSerializationApi::class)
@Serializable
class EntryUsage(
    val item: String,
    val line: String,
    val provenance: Provenance,
    val proposals: Int,
    @SerialName("strikes") @JsonNames("failedRuns") val failedRuns: Int,
    val converted: List<ConvertedNote> = emptyList(),
    val uses: Int = 0,
    val since: UseStamp? = null,
) {
    override fun toString(): String =
        "EntryUsage(provenance=$provenance, proposals=$proposals, failedRuns=$failedRuns, converted=${converted.size}, uses=$uses, stamped=${since != null})"
}

/**
 * The usage of a whole item (spec 22.8.2 and 22.8.3; plan 8H, decision 2): a skill's `SKILL.md`, a routine's
 * `routine.json` or an instructions file's own text, in `customization_usage` by a random id of its own, which is the
 * unit's stable id; [of] is the item's id. Its [provenance], successful [uses], [since] stamp and failed runs since its
 * last successful use ([failedRuns], stored as `strikes`), and, for a routine, its own [replays]. [of] and [provenance]
 * have no default, so that no other usage row reads as one. toString prints only kinds and counts.
 */
@Serializable
class ItemUsage(
    val of: String,
    val provenance: Provenance,
    val uses: Int = 0,
    val since: UseStamp? = null,
    @SerialName("strikes") val failedRuns: Int = 0,
    val replays: Replays? = null,
) {
    /**
     * The stamp of the unit's last successful use (spec 22.6.2 and 22.8.2; plan 8H, "Changes to the design" 11 and 12):
     * [since] only when it has [uses], because without one [since] is its creation's or its first stamp's; null otherwise.
     */
    val lastUse: UseStamp? get() = since?.takeIf { uses > 0 }

    override fun toString(): String = "ItemUsage(provenance=$provenance, uses=$uses, stamped=${since != null}, failedRuns=$failedRuns, replays=$replays)"
}

/**
 * A routine's own replays (spec 22.8.2 and 11.9; plan 8H, decision 9): how many of its replays failed by its own fault in
 * a row ([failedInRow]), and when two of them turned it [off]. The off state lives here, never in `routine.json`.
 */
@Serializable
class Replays(val failedInRow: Int, val off: RoutineOff? = null) {
    override fun toString(): String = "Replays(failedInRow=$failedInRow, off=$off)"
}

/** A routine turned off by its failures (plan 8H, decision 9): the [step] that failed last, and the time [at]. toString prints only the step. */
@Serializable
class RoutineOff(val step: Int, val at: Long) {
    override fun toString(): String = "RoutineOff(step=$step)"
}
