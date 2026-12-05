package dev.kestrel.customization.format

/**
 * Every value that a reader of JSON decodes from a text (spec 22.3.3; plan 8F, "Changes to the design" 9): each string,
 * key or value, after its escapes are read, and each number as the digits that a reader decodes, as lines in the text's
 * order, each object member's key beside its value and an array's items side by side on the line of their key, as
 * [FrontMatterValues] groups a front matter's. It reads the nodes of the one strict reader ([JsonDecoder]), which reads the
 * prompt's form of a skill's JSON file too ([SkillFileText]), and gives [ValuesRead.Unreadable] for a text that is no
 * JSON, so that the gate fails closed. [ValuesRead.Values.escapes] counts the escapes that decode to a character which
 * the source does not show (`\u`, `\b`, `\f`).
 */
object JsonValues {
    fun of(text: String): ValuesRead {
        val lines = Lines()
        val escapes = JsonDecoder.read(text, lines) ?: return ValuesRead.Unreadable
        return ValuesRead.Values(lines.done(), escapes)
    }

    // One open object or array: an object's nodes are its keys and values in turn.
    private class Frame(val mapping: Boolean) {
        var key = true
    }

    private class Lines : JsonSink {
        private val lines = mutableListOf<List<String>>()
        private var line = mutableListOf<String>()
        private val frames = ArrayList<Frame>()

        fun done(): List<List<String>> {
            end()
            return lines
        }

        override fun open(mapping: Boolean) {
            val frame = frames.lastOrNull()
            // An object's own members are lines of their own; an array's items join the line of the key before it.
            if (mapping || frame == null || (frame.mapping && frame.key)) end()
            frames += Frame(mapping)
        }

        override fun close(mapping: Boolean) {
            frames.removeAt(frames.lastIndex)
            end()
            frames.lastOrNull()?.let { if (it.mapping) it.key = !it.key }
        }

        override fun key(key: String) = place(key)

        override fun scalar(value: JsonScalar) = place(
            when (value) {
                is JsonScalar.Text -> value.text
                is JsonScalar.Number -> value.digits
                is JsonScalar.Literal -> null
            },
        )

        // A node takes its slot in its frame: an object's key starts a line, and its value or an array's item joins it.
        private fun place(value: String?) {
            val frame = frames.lastOrNull()
            if (frame != null && frame.mapping && frame.key) end()
            if (value != null) line += value
            if (frame == null || (frame.mapping && !frame.key)) end()
            if (frame != null && frame.mapping) frame.key = !frame.key
        }

        private fun end() {
            if (line.isNotEmpty()) lines += line
            line = mutableListOf()
        }
    }
}
