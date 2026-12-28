package dev.kestrel.agent

import dev.kestrel.agent.loop.Redacted
import dev.kestrel.agent.observe.Quoting
import dev.kestrel.agent.observe.ScreenText
import dev.kestrel.agent.port.DataLine
import dev.kestrel.agent.port.DataResult
import dev.kestrel.safety.Redactor

/**
 * The text of a data tool's result (design D3, D12 and D17; review A3-I1). `:core:datatools` returns each item as one
 * [dev.kestrel.agent.port.DataLine] whose field values are unquoted and unescaped; here each value is redacted with the
 * other values of its line as its neighbours (an SMS's sender and body, a notification's title and messages), and only
 * then quoted and escaped like screen text, so that a line break inside an SMS is still a line break when the redactor
 * reads it. With datamarking, [Quoting] removes the mark from each value and its neighbours before the redaction and
 * marks the value after it (design D13 of sub-project 6). The line's fixed part, the footer and the note are Kestrel's own words.
 */
object DataResultText {
    const val NO_ITEMS = "No items."

    fun of(result: DataResult.Ok, redactor: Redactor, quoting: Quoting): Redacted {
        val lines = result.lines.map { line(it, redactor, quoting) }
        val body = lines.ifEmpty { listOf(NO_ITEMS) } + listOfNotNull(result.footer, result.note)
        return Redacted.kestrel(body.joinToString("\n"))
    }

    /** One item as its line of a result's text: Kestrel's fixed part, then each field's name and its value. */
    fun line(line: DataLine, redactor: Redactor, quoting: Quoting): String {
        val fields = values(line, redactor, quoting).mapIndexed { index, value -> "${line.fields[index].name}: ${quoting.quote(value, ScreenText.VALUE_LIMIT)}" }
        return (listOf(line.fixed).filter { it.isNotBlank() } + fields).joinToString(" · ")
    }

    /** Each field's value of [line] as the result's text holds it before the quoting: cleaned and redacted ([value]). */
    fun values(line: DataLine, redactor: Redactor, quoting: Quoting): List<String> = line.fields.indices.map { value(line, it, redactor, quoting) }

    /** The value of [line]'s field [index], cleaned and redacted with the line's other cleaned values as its neighbours. */
    fun value(line: DataLine, index: Int, redactor: Redactor, quoting: Quoting): String {
        val neighbours = line.fields.filterIndexed { other, _ -> other != index }.map { quoting.clean(it.value) }
        return redactor.redact(quoting.clean(line.fields[index].value), neighbours)
    }
}
