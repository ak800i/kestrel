package dev.kestrel.conversation.transcript

import dev.kestrel.conversation.model.CommandRecord
import dev.kestrel.conversation.model.LineKind
import dev.kestrel.conversation.model.RecordLine

/**
 * The transcript's events of a record's changes (spec 22.2.2; plan 8A): a new record's request, each line that a change
 * added, and the final answer when a change set it, so that every line that a record gains, from a run, a local request
 * or the conversation itself, is an event in its order. A record keeps at most `RecordBuilder.MAX_LINES` lines and counts
 * those that it dropped, so a change's lines are those that its line count and its dropped count grew by. Each text is in
 * its record's form, redacted once, as the record keeps it.
 */
internal object RecordEvents {
    fun started(record: CommandRecord): List<TranscriptEvent> =
        listOf(TranscriptEvent.OwnerLine(OwnerLineKind.REQUEST, record.typed(), record.channel))

    fun changed(before: CommandRecord, after: CommandRecord): List<TranscriptEvent> {
        val added = (after.lines.size + after.droppedLines) - (before.lines.size + before.droppedLines)
        val lines = after.lines.takeLast(added.coerceIn(0, after.lines.size)).map(::event)
        val answer = after.answer?.takeIf { before.answer == null }?.let { TranscriptEvent.KestrelLine(KestrelLineKind.ANSWER, it) }
        return lines + listOfNotNull(answer)
    }

    private fun event(line: RecordLine): TranscriptEvent = when (line.kind) {
        LineKind.KESTREL_SAID -> TranscriptEvent.KestrelLine(KestrelLineKind.SAID, line.text)
        LineKind.KESTREL_ASKED -> TranscriptEvent.KestrelLine(KestrelLineKind.ASKED, line.text)
        LineKind.NOTE -> TranscriptEvent.KestrelLine(KestrelLineKind.NOTE, line.text)
        LineKind.OWNER_ANSWERED -> TranscriptEvent.OwnerLine(OwnerLineKind.ANSWERED, line.text, line.channel)
        LineKind.OWNER_STEERED -> TranscriptEvent.OwnerLine(OwnerLineKind.STEERED, line.text, line.channel)
        LineKind.OWNER_CONTINUED -> TranscriptEvent.OwnerLine(OwnerLineKind.CONTINUED, line.text, line.channel)
        LineKind.OWNER_TOO_LATE -> TranscriptEvent.OwnerLine(OwnerLineKind.TOO_LATE, line.text, line.channel)
    }
}
