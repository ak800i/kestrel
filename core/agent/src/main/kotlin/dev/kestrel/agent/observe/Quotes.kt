package dev.kestrel.agent.observe

import dev.kestrel.commands.text.Normalizer

/**
 * The parts of a text outside and inside double quotes, as Kestrel's escaping writes them (`ScreenText.escape`): a
 * backslash escapes the character after it, so an escaped quote never opens or closes one, and no quote spans a line
 * break. These parts are the units that datamarking marks and that the record of a run reads (spec 11.3 and 16.5).
 */
internal object Quotes {
    /** A part of a line: its [text] without the quotes around it; a [quoted] part is [closed] unless its line ended first. */
    class Part(val text: String, val quoted: Boolean, val closed: Boolean = true)

    /** The parts of each line of [text] ([Normalizer.lines], the one line rule), in their order; a line break ends every part. */
    fun parts(text: String): List<Part> = Normalizer.lines(text).flatMap(::lineParts)

    private fun lineParts(line: String): List<Part> {
        val parts = mutableListOf<Part>()
        var start = 0
        var quoted = false
        var escaped = false
        line.forEachIndexed { index, char ->
            when {
                escaped -> escaped = false
                char == '\\' -> escaped = true
                char == '"' -> {
                    parts += Part(line.substring(start, index), quoted)
                    quoted = !quoted
                    start = index + 1
                }
            }
        }
        parts += Part(line.substring(start), quoted, closed = !quoted)
        return parts
    }
}
