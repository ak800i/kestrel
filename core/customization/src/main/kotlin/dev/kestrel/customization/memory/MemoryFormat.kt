package dev.kestrel.customization.memory

import dev.kestrel.agent.guidance.Applies
import dev.kestrel.agent.guidance.MemoryEntry
import dev.kestrel.customization.format.Fenced
import dev.kestrel.customization.format.FrontMatter
import dev.kestrel.customization.format.FrontMatterField
import dev.kestrel.customization.format.FrontMatterRead
import dev.kestrel.customization.format.FrontMatterValues
import dev.kestrel.customization.format.Layout
import dev.kestrel.customization.format.NotUsedReason
import dev.kestrel.customization.format.PathCheck
import dev.kestrel.customization.format.PathRefusal
import dev.kestrel.customization.format.ScopeRead
import dev.kestrel.customization.format.Scopes
import dev.kestrel.customization.format.TextFile
import dev.kestrel.customization.format.TextRead
import dev.kestrel.customization.format.ValuesRead

/** A memory file as read (spec 22.3.5). toString prints only kinds and counts. */
sealed interface MemoryRead {
    /**
     * A file that Kestrel uses: its [name] (the front matter's, or the file's), its [description], which is only shown,
     * where it [applies] (always without `applyTo`), its decoded [text] and its entry [lines] by their index, from which
     * its [entries] in order, how many entry lines it could not read ([unreadable]) and how many it left out as longer
     * than an entry may be ([tooLong]) follow, and the front matter's other keys.
     */
    data class Used(
        val name: String,
        val description: String?,
        val applies: Applies,
        val text: String,
        val lines: List<EntryLine>,
        val unknownKeys: List<String>,
    ) : MemoryRead {
        val entries: List<MemoryEntry> get() = lines.mapNotNull { it.entry }
        val unreadable: Int get() = lines.count { it.problem == EntryProblem.UNREADABLE }
        val tooLong: Int get() = lines.count { it.problem == EntryProblem.TOO_LONG }

        override fun toString(): String = "Used(applies=$applies, entries=${entries.size}, unreadable=$unreadable, tooLong=$tooLong)"
    }

    data class NotUsed(val reason: NotUsedReason) : MemoryRead
}

/** Why an entry line is not read: its JSON string does not decode, or it is longer than [EntryText.LIMIT]. */
enum class EntryProblem(val wire: String) {
    UNREADABLE("unreadable"),
    TOO_LONG("too-long"),
}

/** One entry line of a memory file's text: its [index] among the text's lines, and its [entry] or its [problem]. */
data class EntryLine(val index: Int, val entry: MemoryEntry?, val problem: EntryProblem?) {
    override fun toString(): String = "EntryLine(index=$index, entry=$entry, problem=$problem)"
}

/**
 * Memory files (spec 22.3.5; plan 8E): optional front matter with `name`, `description` and `applyTo`, then the owner's
 * text, in which each top-level list item of one line (`- …` at the line's start) is an entry ([EntryText]); headings,
 * nested items and other text are the owner's own notes to himself and are not read. The edits ([added], [replaced],
 * [removed]) change one entry's line and keep every other line and the file's line ends, so that the owner's file stays
 * his.
 */
object MemoryFormat {
    private const val ITEM = "- "
    private const val DESCRIPTION_LIMIT = 1_024
    private const val NAME_LIMIT = 64
    private val KNOWN = setOf("name", "description", "applyTo")

    fun read(path: String, bytes: ByteArray): MemoryRead {
        val fileName = when (val check = Layout.check(path)) {
            is PathCheck.Memory -> check.name
            is PathCheck.Instructions, is PathCheck.Skill, is PathCheck.Routine, is PathCheck.SkillFile ->
                return MemoryRead.NotUsed(NotUsedReason.Path(PathRefusal.NOT_MEMORY))
            is PathCheck.Refused -> return MemoryRead.NotUsed(NotUsedReason.Path(check.reason))
        }
        val text = when (val read = TextFile.read(bytes)) {
            is TextRead.Text -> read.text
            is TextRead.Refused -> return MemoryRead.NotUsed(NotUsedReason.Text(read.reason))
        }
        val fields = when (val front = FrontMatter.read(text)) {
            is FrontMatterRead.None -> emptyMap()
            is FrontMatterRead.Refused -> return MemoryRead.NotUsed(NotUsedReason.FrontMatter(front.line, front.problem))
            is FrontMatterRead.Fields -> front.fields
        }
        val name = FrontMatterField.text(fields, "name", NAME_LIMIT) ?: return MemoryRead.NotUsed(NotUsedReason.Field("name"))
        val description = FrontMatterField.text(fields, "description", DESCRIPTION_LIMIT) ?: return MemoryRead.NotUsed(NotUsedReason.Field("description"))
        val applyTo = FrontMatterField.text(fields, "applyTo", null) ?: return MemoryRead.NotUsed(NotUsedReason.Field("applyTo"))
        val applies = when (val value = applyTo.value) {
            null -> Applies.Always
            else -> when (val scopes = Scopes.read(value)) {
                ScopeRead.Always -> Applies.Always
                is ScopeRead.Scoped -> Applies.Scoped(scopes.scopes)
                is ScopeRead.Unreadable -> return MemoryRead.NotUsed(NotUsedReason.Scope(scopes.scope))
            }
        }
        return MemoryRead.Used(
            name = name.value?.trim()?.takeIf { it.isNotEmpty() } ?: fileName,
            description = description.value?.trim()?.takeIf { it.isNotEmpty() },
            applies = applies,
            text = text,
            lines = entryLines(text),
            unknownKeys = fields.keys.filter { it !in KNOWN },
        )
    }

    /** The entry lines of [text], after its front matter, by their index among the text's lines, as a prompt reads them. */
    fun entryLines(text: String): List<EntryLine> = items(text).map { (index, content) ->
        if (content.length > EntryText.LIMIT) {
            EntryLine(index, null, EntryProblem.TOO_LONG)
        } else {
            when (val parsed = EntryText.parse(content)) {
                is EntryParse.Entry -> EntryLine(index, parsed.entry, null)
                EntryParse.Unreadable -> EntryLine(index, null, EntryProblem.UNREADABLE)
            }
        }
    }

    /** [text] with [line] added as its last line, with the end of the text's last line; a file without text is the line alone. */
    fun added(text: String?, line: String): String {
        if (text.isNullOrEmpty()) return line + "\n"
        val end = lastEnd(ended(text))
        return (if (text.endsWith("\n")) text else text + end) + line + end
    }

    /** [text] with its line [index] replaced by [line], which keeps that line's own end. */
    fun replaced(text: String, index: Int, line: String): String = edit(text) { it[index] = Line(line, it[index].end) }

    /** [text] without its line [index] and that line's end. */
    fun removed(text: String, index: Int): String = edit(text) { it.removeAt(index) }

    /**
     * The write gate's decoded reading of a memory file (spec 22.3.3): the front matter's values, and every top-level item
     * line's key and value, or its note, decoded, whatever its length, because another reader of a plain copy decodes an
     * entry that Kestrel's prompts leave out as too long (review); [ValuesRead.Unreadable] when any part cannot be decoded,
     * so that the gate fails closed. Its escapes are the front matter's: the entries' JSON strings are read decoded here.
     */
    fun values(text: String): ValuesRead {
        val front = FrontMatterValues.of(text)
        if (front == ValuesRead.Unreadable) return ValuesRead.Unreadable
        val entries = items(text).map { (_, content) ->
            when (val parsed = EntryText.parse(content)) {
                EntryParse.Unreadable -> return ValuesRead.Unreadable
                is EntryParse.Entry -> when (val entry = parsed.entry) {
                    is MemoryEntry.Alias -> listOf(entry.key, entry.value)
                    is MemoryEntry.Fact -> listOf(entry.key, entry.value)
                    is MemoryEntry.Note -> listOf(entry.text)
                }
            }
        }
        val values = front as? ValuesRead.Values
        return ValuesRead.Values(values?.lines.orEmpty() + entries, values?.escapes ?: 0)
    }

    // Every top-level list item of one line after the front matter, by its index, without its "- ", whatever its length.
    private fun items(text: String): List<Pair<Int, String>> {
        val lines = lines(text)
        return lines.indices.drop(bodyStart(text, lines)).mapNotNull { index ->
            lines[index].takeIf { it.startsWith(ITEM) }?.removePrefix(ITEM)?.takeIf { it.isNotBlank() }?.let { index to it }
        }
    }

    // The text's lines without their line ends.
    private fun lines(text: String): MutableList<String> = ended(text).map { it.content }.toMutableList()

    // One line of a text with its own line end: "\r\n", "\n", or none for the text's last line.
    private class Line(val content: String, val end: String)

    // The text's lines with their own ends, by the same indexes as [lines], so that an edit keeps every other line as it is.
    private fun ended(text: String): MutableList<Line> {
        val parts = text.split("\n")
        return parts.mapIndexed { index, part ->
            when {
                index == parts.lastIndex -> Line(part, "")
                part.endsWith("\r") -> Line(part.removeSuffix("\r"), "\r\n")
                else -> Line(part, "\n")
            }
        }.toMutableList()
    }

    // The end of the text's last line that has one; "\n" for a text of one line.
    private fun lastEnd(lines: List<Line>): String = lines.lastOrNull { it.end.isNotEmpty() }?.end ?: "\n"

    private fun edit(text: String, change: (MutableList<Line>) -> Unit): String {
        val lines = ended(text)
        change(lines)
        return lines.joinToString("") { it.content + it.end }
    }

    // The index of the first line after the front matter; 0 without one.
    private fun bodyStart(text: String, lines: List<String>): Int = when (val fenced = FrontMatter.fenced(text)) {
        is Fenced.Block -> lines.size - lines(fenced.body).size
        else -> 0
    }
}
