package dev.kestrel.agent.loop

import dev.kestrel.agent.OwnerLines
import dev.kestrel.agent.goal.HistoryMatch
import dev.kestrel.agent.goal.HistoryPort
import dev.kestrel.agent.goal.HistoryResult
import dev.kestrel.agent.observe.Quoting
import dev.kestrel.agent.observe.ScreenText
import dev.kestrel.agent.observe.WrittenBy
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * The result of `search_conversations` as the model reads it (design 9.4 of sub-project 7): at most
 * [HistoryPort.MAX_MATCHES] earlier commands in the port's order, best match first, in at most [TOKEN_BUDGET] tokens. Each
 * match names its day, its time and its command's number; what the owner said then and what Kestrel answered, in quotes,
 * the owner's words on a line of [OwnerLines.SAID]; the apps that it used; and its data notes as the model saw them then.
 * Every text is cut at its limit and only then escaped in quotes (`ScreenText.quote`), as a records block writes it, so that
 * everything in it stays data and none can start a line of its own (design 12.1), and every such text but the owner's
 * words is marked as [Quoting] says (design D13 of sub-project 6). The budget counts the marked text as the model reads
 * it, each mark as the token of its own that it costs (`ScreenText.tokens`), so a marked result holds fewer matches or
 * notes than an unmarked one when the budget is tight.
 * Every text was redacted once, when it entered its run, so nothing is redacted here. A data note that would pass the
 * budget is left out with a line that says so; a note whose line would pass it too, and a match that would pass it, are
 * left out whole, and the result's last line counts them, so that nothing leaves the result without a word.
 */
internal object HistoryText {
    const val TOKEN_BUDGET = 1_500
    const val NO_MATCH = "No match."
    const val NO_OTHER = "No other match."
    const val MORE = "More earlier commands match; search with other words or a date range."

    /** A data note's length in a match: the bound of a stored note (plan 7B's `RecordBuilder.TEXT_LIMIT`). */
    const val NOTE_LIMIT = 2_000

    /** The result's [text] and how many matches it shows ([count]). */
    class Shown(val text: Redacted, val count: Int) {
        override fun toString(): String = "Shown(text=$text, count=$count)"
    }

    private val FORMAT = DateTimeFormatter.ofPattern("EEEE, d MMMM yyyy, HH:mm", Locale.ENGLISH)

    fun of(result: HistoryResult, zone: ZoneId, quoting: Quoting): Shown {
        if (result.matches.isEmpty()) return Shown(Redacted.kestrel(NO_MATCH), 0)
        val offered = result.matches.take(HistoryPort.MAX_MATCHES)
        val more = result.more || result.matches.size > offered.size
        // Room for the end line, whichever it becomes: its longest form counts every match and every note.
        val reserve = maxOf(ScreenText.tokens(MORE), ScreenText.tokens(leftOut(offered.size, offered.sumOf { it.data.size })))
        val blocks = mutableListOf<String>()
        var used = 0
        var droppedNotes = 0

        // A block is measured with the newline that follows it, so the blocks and the end line together stay within the budget.
        fun fits(block: String) = used + ScreenText.tokens(block + "\n") + reserve <= TOKEN_BUDGET
        for ((index, match) in offered.withIndex()) {
            var block = head(index + 1, match, zone, quoting)
            if (!fits(block)) break
            for (note in match.data) {
                val full = "  Data: ${note.tool}: " + quoting.quoteWritten(note.text, NOTE_LIMIT, WrittenBy.KESTREL)
                val short = "  Data: ${note.tool}: left out, because the result would be too long."
                val line = listOf(full, short).firstOrNull { fits(block + "\n" + it) }
                if (line == null) droppedNotes++ else block += "\n" + line
            }
            blocks += block
            used += ScreenText.tokens(block + "\n")
        }
        val droppedMatches = offered.size - blocks.size
        val end = when {
            droppedMatches > 0 || droppedNotes > 0 -> leftOut(droppedMatches, droppedNotes)
            more -> MORE
            else -> NO_OTHER
        }
        return Shown(Redacted.kestrel((blocks + end).joinToString("\n")), blocks.size)
    }

    private fun head(number: Int, match: HistoryMatch, zone: ZoneId, quoting: Quoting): String {
        val time = FORMAT.format(Instant.ofEpochMilli(match.atMillis).atZone(zone))
        val lines = mutableListOf("Match $number · $time · command ${match.command} of that conversation")
        lines += "  " + OwnerLines.said(match.request, ScreenText.VALUE_LIMIT)
        match.answer?.let { lines += "  Kestrel answered: " + quoting.quoteWritten(it, ScreenText.VALUE_LIMIT, WrittenBy.MODEL) }
        if (match.apps.isNotEmpty()) lines += "  Apps: " + match.apps.joinToString(", ") { quoting.quote(it, ScreenText.LABEL_LIMIT) }
        return lines.joinToString("\n")
    }

    /** The end line that counts what the budget left out: [matches] whole matches and [notes] data notes of the matches shown. */
    private fun leftOut(matches: Int, notes: Int): String {
        val parts = listOfNotNull(
            if (matches > 0) "$matches more ${if (matches == 1) "match" else "matches"}" else null,
            if (notes > 0) "$notes data ${if (notes == 1) "note" else "notes"}" else null,
        )
        val verb = if (parts.size == 1 && (matches == 1 || notes == 1)) "is" else "are"
        return "${parts.joinToString(" and ")} $verb left out, because the result would be too long; search with other words or a date range."
    }
}
