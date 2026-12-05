package dev.kestrel.conversation.context

import dev.kestrel.agent.OwnerLines
import dev.kestrel.agent.goal.Checklist
import dev.kestrel.agent.goal.ChecklistItem
import dev.kestrel.agent.goal.ChecklistRules
import dev.kestrel.agent.goal.ChecklistText
import dev.kestrel.agent.goal.SteerChannel
import dev.kestrel.agent.observe.Quoting
import dev.kestrel.agent.observe.ScreenText
import dev.kestrel.agent.observe.WrittenBy
import dev.kestrel.conversation.model.CommandRecord
import dev.kestrel.conversation.model.DataNote
import dev.kestrel.conversation.model.InputChannel
import dev.kestrel.conversation.model.LineKind
import dev.kestrel.conversation.model.RecordLine
import dev.kestrel.conversation.model.toSteer
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * The lines of a record in the records block (design 8.2 and 8.4 of sub-project 7), Kestrel's own text: the owner's words
 * in plan 7A's `OwnerLines` ("The owner said:", "The owner added"), which its system prompt counts as his, and every other
 * text as data. Every text of a record, his words and the texts from outside alike (an app's label, a data note with its
 * contacts' names, a line or a ledger line with the screen's labels), is cut at its cap and only then escaped in quotes, by
 * [quoted] or, for his words, by `OwnerLines` in the same way, so that none can close its quote or start a line of its own,
 * such as a forged "The owner said:". With datamarking, every quoted text but the owner's words is marked as the round's
 * [Quoting] says (design D13 of sub-project 6); the record itself holds no mark.
 */
internal object RecordLines {
    const val MAX_APPS = 5

    /** Where a line of the owner's steering that came after the goal's final words stands. */
    const val TOO_LATE = "too late for this goal"

    private val TIME = DateTimeFormatter.ofPattern("HH:mm", Locale.ENGLISH)

    fun head(record: CommandRecord, zone: ZoneId): String {
        val time = TIME.format(Instant.ofEpochMilli(record.atWall).atZone(zone))
        return "Command ${record.number}, at $time (${spokenOrTyped(record.channel)}):"
    }

    fun request(record: CommandRecord, cap: Int): String = "  " + OwnerLines.said(record.request, cap)

    /**
     * The skill that the owner typed the command with by its `/` (spec 22.6.3; plan 8F, fix 93), as data: its name is its
     * author's words, never his, so it stands on Kestrel's own line, apart from his request. The line says that the skill
     * started only when the command's run held it in its context ([CommandRecord.skillStarted]); a `/name` of no skill that
     * he could start is named as one that started nothing. Null for a command without a `/`.
     */
    fun skill(record: CommandRecord, quoting: Quoting): String? = record.skill?.let { name ->
        val shown = quoted(name, ScreenText.LABEL_LIMIT, quoting)
        if (record.skillStarted) "  Started with the skill: $shown" else "  The owner typed / and the name $shown, which started no skill."
    }

    fun answer(record: CommandRecord, cap: Int, quoting: Quoting): String =
        record.answer?.let { "  Kestrel answered: " + written(it, cap, quoting, WrittenBy.MODEL) } ?: "  Kestrel gave no final answer."

    fun end(record: CommandRecord): String = "  It ended: " + (record.end?.name?.lowercase()?.replace('_', ' ') ?: "not yet") + "."

    /** The last [MAX_APPS] apps that the command used, the latest last (design 8.3). */
    fun apps(record: CommandRecord, quoting: Quoting): String? =
        record.apps.takeLast(MAX_APPS).takeIf { it.isNotEmpty() }?.joinToString(", ", prefix = "  Apps: ") { quoted(it.label, ScreenText.LABEL_LIMIT, quoting) }

    /** The checklist's line of counts, such as "12 done, 1 skipped, 0 failed" (plan 7A's `ChecklistText.closed`). */
    fun counts(checklist: Checklist): String = "  Checklist: ${ChecklistText.closed(checklist)}" + if (checklist.open.isEmpty()) "." else "; open:"

    /** A condensed record's checklist: its progress (plan 7A's `ChecklistText.progress`), which names the open items. */
    fun progress(checklist: Checklist, cap: Int, quoting: Quoting): String = "  Checklist: " + written(ChecklistText.progress(checklist), cap, quoting, WrittenBy.MODEL)

    fun item(item: ChecklistItem, quoting: Quoting): String =
        "    ${item.id} [${item.state.wire}] ${written(item.text, ChecklistRules.TEXT_LIMIT, quoting, WrittenBy.MODEL)}"

    /**
     * A data note as one line: the result's text as the model saw it, with its own quotes, cut at [cap] and only then quoted
     * and escaped, so that a cut inside one of its values never leaves the line's quote open.
     */
    fun data(note: DataNote, cap: Int, quoting: Quoting): String =
        "  Data from ${note.tool} at ${if (note.routine) "routine step" else "step"} ${note.step}: " + written(note.text, cap, quoting, WrittenBy.KESTREL)

    /** A condensed record's line for a data note: how many items the result gave, such as "list_sms gave 5 items". */
    fun gave(note: DataNote): String = "  Data: ${note.tool} gave ${note.items} ${if (note.items == 1) "item" else "items"}."

    fun line(line: RecordLine, cap: Int, quoting: Quoting): String = when (line.kind) {
        LineKind.KESTREL_SAID -> "  Kestrel said: " + written(line.text, cap, quoting, WrittenBy.MODEL)
        LineKind.KESTREL_ASKED -> "  Kestrel asked: " + written(line.text, cap, quoting, WrittenBy.MODEL)
        LineKind.OWNER_ANSWERED, LineKind.OWNER_CONTINUED -> "  " + OwnerLines.said(line.text, cap)
        LineKind.OWNER_STEERED -> "  " + OwnerLines.added(steerChannel(line.channel), null, line.text, cap)
        LineKind.OWNER_TOO_LATE -> "  " + OwnerLines.added(steerChannel(line.channel), TOO_LATE, line.text, cap)
        LineKind.NOTE -> "  Note: " + written(line.text, cap, quoting, WrittenBy.MODEL)
    }

    fun did(line: String, cap: Int, quoting: Quoting): String = "  Kestrel did: " + written(line, cap, quoting, WrittenBy.KESTREL)

    /** "(2 earlier data notes of this command are left out.)", for [one] "data note" and [many] "data notes". */
    fun leftOut(count: Int, one: String, many: String): String =
        "  ($count earlier ${if (count == 1) "$one of this command is" else "$many of this command are"} left out.)"

    /**
     * The one form of a record's text in a line: cut at [cap] with "…", then escaped as screen text is and put in quotes
     * (`ScreenText.quote`), and marked by [quoting] with datamarking (design D13 of sub-project 6). The text was redacted
     * once, when it entered the record (design 8.2).
     */
    private fun quoted(text: String, cap: Int, quoting: Quoting): String = quoting.quote(text, cap)

    /**
     * A text of the record that Kestrel or the model wrote, [by], in the same form as [quoted]: its own words are data but
     * no untrusted text, so only the untrusted texts that Kestrel's own line quotes count as read (spec 16.5).
     */
    private fun written(text: String, cap: Int, quoting: Quoting, by: WrittenBy): String = quoting.quoteWritten(text, cap, by)

    private fun spokenOrTyped(channel: InputChannel?): String = steerChannel(channel).wire

    // A line without its channel was typed, as Kestrel's own lines have none.
    private fun steerChannel(channel: InputChannel?): SteerChannel = channel?.toSteer() ?: SteerChannel.TYPED
}
