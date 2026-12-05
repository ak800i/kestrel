package dev.kestrel.customization.format

/**
 * How every reader of a file decodes it, by its path's extension in any case (spec 22.3.3; plan 8F): a JSON file's
 * strings and numbers, a Markdown file's front matter, or nothing beyond its text. The one rule by which the write gate
 * ([dev.kestrel.customization.gate.GateReading]) and a prompt ([SkillFileText]) read a skill's file.
 */
internal enum class TextForm {
    JSON,
    MARKDOWN,
    PLAIN,
    ;

    companion object {
        fun of(path: String): TextForm = when {
            path.endsWith(".json", ignoreCase = true) -> JSON
            path.endsWith(".md", ignoreCase = true) -> MARKDOWN
            else -> PLAIN
        }
    }
}

/**
 * A skill's file as it enters a prompt (spec 22.3.3, 22.5.4 and 22.6.2; plan 8F, fix 93): the decoded text that the write
 * gate reads too, so that the redactor on entry sees what the model reads and no escape hides a secret from it. A JSON
 * file enters decoded, written out again with every key and string as its characters (only `"` and `\` escaped) and each
 * number as its decoded digits ([JsonDecoder], the gate's reader); a Markdown file enters as its front matter's decoded
 * scalars between its fences and then its body, as a `SKILL.md`'s decoded fields and body enter; any other text file as it
 * is. The model may read a file only by this reading: a file whose extension is no text file's (`.md`, `.txt`, `.json`,
 * `.csv`, in any case) and that is no script (`scripts/`), whose bytes are no text by [TextFile]'s rule, or that does not
 * decode, as a JSON file that is no JSON or a front matter that the parser cannot read, is not loadable, as the gate fails
 * closed on it.
 */
object SkillFileText {
    private val TEXT_EXTENSIONS = setOf("md", "txt", "json", "csv")
    private const val FENCE = "---"

    /** The text of a skill's [file] (its path relative to the skill's folder) with [bytes] as a prompt reads it; null when the model may not read it. */
    fun of(file: String, bytes: ByteArray): String? {
        val extension = file.substringAfterLast('/').substringAfterLast('.', "").lowercase()
        if (!SkillLinks.script(file) && extension !in TEXT_EXTENSIONS) return null
        val text = (TextFile.read(bytes) as? TextRead.Text)?.text ?: return null
        return when (TextForm.of(file)) {
            TextForm.JSON -> json(text)
            TextForm.MARKDOWN -> markdown(text)
            TextForm.PLAIN -> text
        }
    }

    private fun json(text: String): String? {
        val written = Written()
        JsonDecoder.read(text, written) ?: return null
        return written.text()
    }

    // A Markdown file's decoded front matter, one line per line of [FrontMatterValues], between its fences, then its body.
    private fun markdown(text: String): String? = when (val values = FrontMatterValues.of(text)) {
        ValuesRead.None -> text
        ValuesRead.Unreadable -> null
        is ValuesRead.Values -> {
            val block = FrontMatter.fenced(text) as Fenced.Block
            val lines = values.lines.map { line -> line.first() + if (line.size > 1) ": " + line.drop(1).joinToString(", ") else "" }
            (listOf(FENCE) + lines + FENCE).joinToString("\n") + "\n" + block.body
        }
    }

    // A JSON text written out again from its decoded nodes, compact, so that its length never grows with its nesting.
    private class Written : JsonSink {
        private val out = StringBuilder()

        // Whether each open node has had no item yet.
        private val empty = ArrayList<Boolean>()

        // Whether the next node is an object member's value, which follows its key without a comma.
        private var value = false

        fun text(): String = out.toString()

        override fun open(mapping: Boolean) {
            item()
            out.append(if (mapping) '{' else '[')
            empty += true
        }

        override fun close(mapping: Boolean) {
            empty.removeAt(empty.lastIndex)
            out.append(if (mapping) '}' else ']')
        }

        override fun key(key: String) {
            item()
            string(key)
            out.append(": ")
            value = true
        }

        override fun scalar(value: JsonScalar) {
            item()
            when (value) {
                is JsonScalar.Text -> string(value.text)
                is JsonScalar.Number -> out.append(value.digits)
                is JsonScalar.Literal -> out.append(value.word)
            }
        }

        // A node's place: after its key, or after a comma when it is not its object's or array's first.
        private fun item() {
            if (value) {
                value = false
                return
            }
            if (empty.isEmpty()) return
            if (!empty.last()) out.append(", ")
            empty[empty.lastIndex] = false
        }

        private fun string(text: String) {
            out.append('"')
            for (char in text) {
                if (char == '"' || char == '\\') out.append('\\')
                out.append(char)
            }
            out.append('"')
        }
    }
}
