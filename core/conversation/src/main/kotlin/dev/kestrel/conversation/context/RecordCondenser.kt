package dev.kestrel.conversation.context

import dev.kestrel.agent.observe.Quoting
import dev.kestrel.conversation.model.CommandRecord
import java.time.ZoneId

/**
 * The older records of a conversation, condensed by code (design 8.3 of sub-project 7). At the start of each new command
 * every earlier record but the newest is marked [CommandRecord.condensed], once, and stays so, also after the conversation
 * is continued. A condensed record keeps all its parts for the search and the transcript; in the records block it shows
 * only its request, the skill that the owner started it with (plan 8F, fix 93), its answer, its end, its apps, its
 * checklist's progress and one line per data note, which depend on
 * its own fields, the zone of its time and the round's datamarking only, so its text in the block never changes within a
 * zone and a setting.
 */
object RecordCondenser {
    /** The request's and the answer's length in a condensed record. */
    const val CAP = 200

    fun condense(earlier: List<CommandRecord>): List<CommandRecord> =
        earlier.mapIndexed { index, record -> if (index < earlier.lastIndex && !record.condensed) record.copy(condensed = true) else record }

    fun lines(record: CommandRecord, zone: ZoneId, quoting: Quoting): List<String> = listOfNotNull(
        RecordLines.head(record, zone),
        RecordLines.request(record, CAP),
        RecordLines.skill(record, quoting),
        RecordLines.answer(record, CAP, quoting),
        RecordLines.end(record),
        RecordLines.apps(record, quoting),
        record.checklist?.let { RecordLines.progress(it, CAP, quoting) },
    ) + record.data.map(RecordLines::gave)
}
