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
     * where it [applies] (always without `applyTo`), its [entries] in order, how many entry lines it could not read
     * ([unreadable]) or left out as longer than an entry may be ([tooLong]), and the front matter's other keys.
     */
    data class Used(
        val name: String,
        val description: String?,
        val applies: Applies,
        val entries: List<MemoryEntry>,
        val unreadable: Int,
        val tooLong: Int,
        val unknownKeys: List<String>,
    ) : MemoryRead {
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
class EntryLine(val index: Int, val entry: MemoryEntry?, val problem: EntryProblem?) {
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
    private val UNICODE_ESCAPE = Regex("""\\u[0-9a-fA-F]{4}""")

    fun read(path: String, bytes: ByteArray): MemoryRead {
        val fileName = when (val check = Layout.check(path)) {
            is PathCheck.Memory -> check.name
            is PathCheck.Instructions -> return MemoryRead.NotUsed(NotUsedReason.Path(PathRefusal.NOT_MEMORY))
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
        val lines = entryLines(text)
        return MemoryRead.Used(
            name = name.value?.trim()?.takeIf { it.isNotEmpty() } ?: fileName,
            description = description.value?.trim()?.takeIf { it.isNotEmpty() },
            applies = applies,
            entries = lines.mapNotNull { it.entry },
            unreadable = lines.count { it.problem == EntryProblem.UNREADABLE },
            tooLong = lines.count { it.problem == EntryProblem.TOO_LONG },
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

    /** [text] with [line] added as its last line; a file without text is the line alone. */
    fun added(text: String?, line: String): String {
        if (text.isNullOrEmpty()) return line + "\n"
        val end = lineEnd(text)
        return (if (text.endsWith("\n")) text else text + end) + line + end
    }

    /** [text] with its line [index] replaced by [line]. */
    fun replaced(text: String, index: Int, line: String): String = edit(text) { it[index] = line }

    /** [text] without its line [index]. */
    fun removed(text: String, index: Int): String = edit(text) { it.removeAt(index) }

    /**
     * The write gate's decoded reading of a memory file (spec 22.3.3): the front matter's values, and every top-level item
     * line's key and value, or its note, decoded, whatever its length, because another reader of a plain copy decodes an
     * entry that Kestrel's prompts leave out as too long (review); [ValuesRead.Unreadable] when any part cannot be decoded,
     * so that the gate fails closed. Its escapes are the front matter's and the `\u` escapes of the entries' JSON strings,
     * which decode to characters that the source does not show.
     */
    fun values(text: String): ValuesRead {
        val front = FrontMatterValues.of(text)
        if (front == ValuesRead.Unreadable) return ValuesRead.Unreadable
        val items = items(text)
        val entries = items.map { (_, content) ->
            when (val parsed = EntryText.parse(content)) {
                EntryParse.Unreadable -> return ValuesRead.Unreadable
                is EntryParse.Entry -> when (val entry = parsed.entry) {
                    is MemoryEntry.Alias -> listOf(entry.key, entry.value)
                    is MemoryEntry.Fact -> listOf(entry.key, entry.value)
                    is MemoryEntry.Note -> listOf(entry.text)
                }
            }
        }
        val escapes = items.sumOf { (_, content) -> UNICODE_ESCAPE.findAll(content).count() }
        val frontLines = (front as? ValuesRead.Values)?.lines.orEmpty()
        return ValuesRead.Values(frontLines + entries, ((front as? ValuesRead.Values)?.escapes ?: 0) + escapes)
    }

    // Every top-level list item of one line after the front matter, by its index, without its "- ", whatever its length.
    private fun items(text: String): List<Pair<Int, String>> {
        val lines = lines(text)
        return lines.indices.drop(bodyStart(text, lines)).mapNotNull { index ->
            lines[index].takeIf { it.startsWith(ITEM) }?.removePrefix(ITEM)?.takeIf { it.isNotBlank() }?.let { index to it }
        }
    }

    // The text's lines without their line ends, so that an edit keeps every other line as it is.
    private fun lines(text: String): MutableList<String> = text.split("\n").map { it.removeSuffix("\r") }.toMutableList()

    private fun lineEnd(text: String): String = if ("\r\n" in text) "\r\n" else "\n"

    private fun edit(text: String, change: (MutableList<String>) -> Unit): String {
        val end = lineEnd(text)
        val lines = lines(text)
        change(lines)
        return lines.joinToString(end)
    }

    // The index of the first line after the front matter; 0 without one.
    private fun bodyStart(text: String, lines: List<String>): Int = when (val fenced = FrontMatter.fenced(text)) {
        is Fenced.Block -> lines.size - lines(fenced.body).size
        else -> 0
    }
}
