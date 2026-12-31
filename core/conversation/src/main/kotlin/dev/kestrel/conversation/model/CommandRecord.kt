package dev.kestrel.conversation.model

import dev.kestrel.agent.EndReason
import dev.kestrel.agent.goal.Checklist
import dev.kestrel.agent.guidance.GuidancePin
import kotlinx.serialization.Serializable

/**
 * The structured summary of one command (design 8.1 of sub-project 7), which later commands get as context, which the
 * search reads and from which the conversation screen draws its transcript. Every text was redacted once when it entered,
 * and names each vault value by its kind's words. [answer] is the final sentence in its spoken form and [end] the goal's
 * end, both null while the goal works. [allowance] holds the wire names of the categories that the request and its
 * steering asked for (D16). [request] is the owner's words: after a skill's `/`, only the task that he typed after its
 * name, because the name is the skill's author's words (spec 22.5.4; plan 8F, fix 93). [droppedLines] and [droppedData] count what the store's bounds left out. [condensed] is set
 * once, when a newer command made this one an older record of the block (design 8.3). [pin] is the approved revisions
 * that the command pinned at its first round, with their context (spec 22.5.2; plan 8C), which every later round of it
 * reads. [secretTyped] is set, for good, once a round of the command's goal is about to type a vault value (plan 8E):
 * every later round of it, also one restored after Kestrel's process ended, learns no route. [loaded] names, each once and
 * in the order of their first load, the skills and instructions files that the goal's runs loaded with `skill` (spec
 * 22.6.2; plan 8F), which a resumed round's task message names. [skill] names the skill that the owner started the
 * command with by its `/` (spec 22.6.3; plan 8F), which every round of the command holds in its context. [skillStarted] is
 * set once a run of the command held that skill in its context; a `/name` of no skill that the owner could start never sets
 * it, and a record stored before the field (an earlier plan 8F build) reads as not started. [acted] is set once a round did
 * something that can change the phone, also when no line of the [ledger] names it, so that the goal's end never says that
 * Kestrel changed nothing (spec 14.5). [webUsed] and [screenWaitUsed] are set, for good, before a round uses
 * a web tool (D55) or watches a page (spec 11.7):
 * no round of the goal is recorded as a routine from then on. toString prints only counts.
 */
@Serializable
data class CommandRecord(
    val number: Int,
    val atWall: Long,
    val channel: InputChannel,
    val request: String,
    val lines: List<RecordLine> = emptyList(),
    val answer: String? = null,
    val end: EndReason? = null,
    val data: List<DataNote> = emptyList(),
    val apps: List<AppUse> = emptyList(),
    val ledger: List<String> = emptyList(),
    val checklist: Checklist? = null,
    val allowance: Set<String> = emptySet(),
    val droppedLines: Int = 0,
    val droppedData: Int = 0,
    val condensed: Boolean = false,
    val pin: GuidancePin? = null,
    val secretTyped: Boolean = false,
    val loaded: List<String> = emptyList(),
    val skill: String? = null,
    val skillStarted: Boolean = false,
    val acted: Boolean = false,
    val webUsed: Boolean = false,
    val screenWaitUsed: Boolean = false,
) {
    /**
     * The command as the owner typed it, for the screens and the search only (spec 22.6.3; plan 8F, fix 93): `/<skill>`
     * and the [request] after it when he started a skill, else the [request]. Nothing that grants, matches or counts as
     * his words reads it: the skill's name is its author's words.
     */
    fun typed(): String = skill?.let { name -> listOf("/$name", request).filter { it.isNotEmpty() }.joinToString(" ") } ?: request

    override fun toString(): String =
        "CommandRecord(number=$number, channel=$channel, request=${request.length} chars, lines=${lines.size}, " +
            "answer=${answer?.length}, end=$end, data=${data.size}, apps=${apps.size}, ledger=${ledger.size}, " +
            "checklist=$checklist, allowance=${allowance.sorted()}, dropped=$droppedLines/$droppedData, condensed=$condensed, pin=$pin, secretTyped=$secretTyped, loaded=${loaded.size}, " +
            "skill=${skill?.length}, skillStarted=$skillStarted, acted=$acted, webUsed=$webUsed, screenWaitUsed=$screenWaitUsed)"
}

/**
 * One line of a command's dialogue: what Kestrel said or asked, or what the owner answered, added or continued, or added
 * after the goal had given its final words, which no round took (review of plan 7B's Task 10: I3).
 */
@Serializable
data class RecordLine(val kind: LineKind, val text: String, val channel: InputChannel? = null) {
    override fun toString(): String = "RecordLine(kind=$kind, text=${text.length} chars, channel=$channel)"
}

/** A line's kind; the [owners] kinds are the owner's own words, which count as his in later commands (D8). */
enum class LineKind(val owners: Boolean) {
    KESTREL_SAID(false),
    KESTREL_ASKED(false),
    OWNER_ANSWERED(true),
    OWNER_STEERED(true),
    OWNER_CONTINUED(true),
    OWNER_TOO_LATE(true),
    NOTE(false),
}

/**
 * A data tool's result as the model saw it, quoted and escaped, so that it stays marked as data (design 8.2), and without
 * datamarking's marks, which each round writes by its own setting (plan 6C of sub-project 6). [step] is the
 * goal's step, counted across its rounds as the bar counts it (design 10.5), or, when [routine], the step of the replayed
 * routine, which runs before the model's first step and numbers its own steps (plan 7A). [items] is how many items the
 * result held, which a condensed record names (design 8.3); the result's note below them is none.
 */
@Serializable
data class DataNote(val tool: String, val step: Int, val text: String, val items: Int, val routine: Boolean = false) {
    override fun toString(): String = "DataNote(tool=${tool.length} chars, step=$step, items=$items, routine=$routine, text=${text.length} chars)"
}

/** An app that an executed step acted in, by its launcher label. */
@Serializable
data class AppUse(val label: String, val packageName: String) {
    override fun toString(): String = "AppUse(label=${label.length} chars, package=${packageName.length} chars)"
}
