package dev.kestrel.customization.memory

import dev.kestrel.agent.guidance.MemoryAuthor
import dev.kestrel.agent.guidance.MemoryChange
import dev.kestrel.agent.guidance.MemoryCheck
import dev.kestrel.agent.guidance.MemoryEffect
import dev.kestrel.agent.guidance.MemoryEntry
import dev.kestrel.agent.guidance.MemoryRefusal
import dev.kestrel.agent.guidance.MemorySpot
import dev.kestrel.agent.guidance.MemoryWrite
import dev.kestrel.agent.guidance.MemoryWrites
import dev.kestrel.commands.text.Normalizer
import dev.kestrel.customization.format.Layout
import dev.kestrel.customization.format.Limits
import dev.kestrel.customization.format.PathCheck
import dev.kestrel.customization.format.TextFile
import dev.kestrel.customization.format.TextRead
import dev.kestrel.customization.gate.GateResult
import dev.kestrel.customization.gate.WriteGate
import dev.kestrel.customization.store.CustomizationStore
import dev.kestrel.customization.store.Decoded
import dev.kestrel.customization.store.Item
import dev.kestrel.customization.store.ItemKind
import dev.kestrel.customization.store.ItemState
import dev.kestrel.customization.store.Origin
import dev.kestrel.customization.store.Privacy

/**
 * The owner's memory as Kestrel changes it (spec 22.5.5; D44; plan 8E), for the `memory` tool, Kestrel's own "remember"
 * and "forget", and the Memory tab. [check] reads the store's approved memory now and gives the item's whole new content,
 * what it does ([MemoryEffect]) and where ([MemorySpot]), or the reason why Kestrel's code refuses: an entry is one line,
 * readable, whose written form (with its JSON strings) has at most 1,000 characters and passes the write gate as a one-line
 * memory file (no placeholder; the redactor changes nothing in it or its decoded values), and the file stays within 64 KB.
 * [apply] commits that content only while the item is still what the check read (a compare and set), as Kestrel's own
 * revision or the owner's edit, by the store's one rule of privacy: a new memory file that Kestrel makes is private, and
 * any other revision inherits its item's privacy ([Privacy.INHERIT]). An entry is found ([locate]) by its line or its key,
 * first in the store's order, the `facts` items first, whose entries stay aliases or facts; an edit ([MemoryChange.Edited])
 * acts at the spot that its question resolved.
 */
class MemoryWriter(private val store: CustomizationStore, private val gate: WriteGate = WriteGate()) : MemoryWrites {
    override suspend fun check(change: MemoryChange): MemoryCheck = store.reading { read -> checked(read, change) }

    override suspend fun apply(ready: MemoryCheck.Ready, author: MemoryAuthor): MemoryWrite = store.writing { write ->
        val item = ready.item?.let { id -> write.read.item(id)?.takeIf { it.state == ItemState.ACTIVE } }
        val unchanged = if (ready.item == null) write.read.activeAt(ready.path) == null else item != null && item.approved == ready.base && item.path == ready.path
        if (!unchanged) return@writing MemoryWrite.Changed
        // Plan 8E: a memory file that Kestrel makes is private; every other revision inherits its item's privacy, by the
        // store's one rule, so that the owner's memory never becomes a plain file without his explicit publication.
        val privacy = if (item == null && author == MemoryAuthor.KESTREL) Privacy.PRIVATE else Privacy.INHERIT
        val origin = if (author == MemoryAuthor.KESTREL) Origin.Kestrel else Origin.OwnerEditor
        write.commit(item, ready.path, ready.bytes, origin, privacy)
        MemoryWrite.Done(ready.path)
    }

    // An entry of an item's approved revision: its item, the entry, its index (the line's in a file's text, the fact's in a
    // facts item), and the item's text or facts.
    private class Found(val item: Item, val entry: MemoryEntry, val index: Int, val text: String?, val facts: List<StoredFact>?) {
        val spot: MemorySpot get() = MemorySpot(item.path, index, requireNotNull(item.approved))
    }

    private fun checked(read: Decoded, change: MemoryChange): MemoryCheck = when (change) {
        is MemoryChange.Add ->
            if (!MemoryChange.FILE_NAME.matches(change.file)) refused(MemoryRefusal.BAD_FILE)
            else parsed(change.entry) { entry -> added(read, change, Layout.memoryFile(change.file), entry) }
        is MemoryChange.Remember -> remembered(read, change)
        is MemoryChange.Change -> parsed(change.replacement) { entry ->
            val found = locate(read, change.entry, change.path)
            when {
                found == null -> refused(MemoryRefusal.NO_SUCH_ENTRY)
                found.entry == entry -> refused(MemoryRefusal.SAME)
                else -> replaced(change, found, entry)
            }
        }
        is MemoryChange.Remove -> locate(read, change.entry, change.path)?.let { removed(change, it) } ?: refused(MemoryRefusal.NO_SUCH_ENTRY)
        is MemoryChange.Edited -> parsed(change.entry) { entry -> edited(read, change, entry) }
    }

    // Kestrel's own "remember that [key] is [value]": a key that the memory has gets its new value where it is, keeping its
    // kind (a replacement, which the question names as a change); else a new fact in memory/owner.md.
    private fun remembered(read: Decoded, change: MemoryChange.Remember): MemoryCheck {
        val key = change.key.trim()
        val value = change.value.trim()
        if (key.isEmpty() || value.isEmpty()) return refused(MemoryRefusal.EMPTY)
        val found = locate(read, key, null, keyOnly = true)
        val entry = when (val old = found?.entry) {
            is MemoryEntry.Alias -> MemoryEntry.Alias(old.key, value)
            is MemoryEntry.Fact -> MemoryEntry.Fact(old.key, value)
            else -> MemoryEntry.Fact(key, value)
        }
        admitted(entry)?.let { return refused(it) }
        return when {
            found == null -> added(read, change, Layout.OWNER_MEMORY, entry)
            found.entry == entry -> refused(MemoryRefusal.SAME)
            else -> replaced(change, found, entry)
        }
    }

    // The owner's edit of a question (review): at the question's spot while its item is unchanged, else added to its file.
    private fun edited(read: Decoded, change: MemoryChange.Edited, entry: MemoryEntry): MemoryCheck {
        val spot = change.spot ?: return if (Layout.check(change.path) is PathCheck.Memory) added(read, change, change.path, entry) else refused(MemoryRefusal.BAD_FILE)
        val item = read.activeAt(spot.path)?.takeIf { it.approved == spot.base } ?: return refused(MemoryRefusal.CHANGED)
        val found = entries(read, item).firstOrNull { it.index == spot.index } ?: return refused(MemoryRefusal.CHANGED)
        return if (found.entry == entry) refused(MemoryRefusal.SAME) else replaced(change, found, entry)
    }

    private sealed interface Parsed {
        class Ok(val entry: MemoryEntry) : Parsed

        class Refused(val reason: MemoryRefusal) : Parsed
    }

    private fun parsed(text: String, then: (MemoryEntry) -> MemoryCheck): MemoryCheck = when (val parsed = entry(text)) {
        is Parsed.Refused -> refused(parsed.reason)
        is Parsed.Ok -> then(parsed.entry)
    }

    // One proposed line, without the "- " that a model may write: one line and readable, then admitted in its written form.
    private fun entry(text: String): Parsed {
        val line = text.trim().removePrefix("- ").trim()
        val entry = when {
            line.isEmpty() -> return Parsed.Refused(MemoryRefusal.EMPTY)
            line.any { it in LINE_BREAKS } -> return Parsed.Refused(MemoryRefusal.NOT_ONE_LINE)
            else -> when (val parsed = EntryText.parse(line)) {
                is EntryParse.Entry -> parsed.entry
                EntryParse.Unreadable -> return Parsed.Refused(MemoryRefusal.UNREADABLE)
            }
        }
        return admitted(entry)?.let { Parsed.Refused(it) } ?: Parsed.Ok(entry)
    }

    // Review: an entry is checked in the form that the writer writes and the question shows: its written line, JSON strings
    // and all, is one line of at most 1,000 characters, and the write gate passes it as a one-line memory file.
    private fun admitted(entry: MemoryEntry): MemoryRefusal? {
        val written = EntryText.written(entry)
        return when {
            written.isBlank() -> MemoryRefusal.EMPTY
            written.length > EntryText.LIMIT -> MemoryRefusal.TOO_LONG
            written.any { it in LINE_BREAKS } -> MemoryRefusal.NOT_ONE_LINE
            else -> when (gate.check(PROBE, (EntryText.line(entry) + "\n").encodeToByteArray())) {
                GateResult.Passes -> null
                GateResult.Placeholder -> MemoryRefusal.PLACEHOLDER
                is GateResult.Secret -> MemoryRefusal.SECRET
                GateResult.Undecodable, GateResult.NotText -> MemoryRefusal.UNREADABLE
            }
        }
    }

    // [entry] added as the last line of the memory file at [path], a new file when there is none.
    private fun added(read: Decoded, change: MemoryChange, path: String, entry: MemoryEntry): MemoryCheck {
        val item = read.activeAt(path)
        val text = item?.let { textOf(read, it) ?: return refused(MemoryRefusal.FILE_NOT_USED) }
        val bytes = MemoryFormat.added(text, EntryText.line(entry)).encodeToByteArray()
        if (bytes.size > Limits.FILE) return refused(MemoryRefusal.FILE_FULL)
        return MemoryCheck.Ready(change, MemoryEffect.Add, path, EntryText.written(entry), item?.id, item?.approved, bytes)
    }

    private fun replaced(change: MemoryChange, found: Found, entry: MemoryEntry): MemoryCheck {
        val bytes = when {
            found.facts != null -> {
                val kind = when (entry) {
                    is MemoryEntry.Alias -> FactWord.ALIAS
                    is MemoryEntry.Fact -> FactWord.FACT
                    is MemoryEntry.Note -> return refused(MemoryRefusal.STRUCTURED)
                }
                val old = found.facts[found.index]
                FactsFormat.write(found.facts.toMutableList().also { it[found.index] = StoredFact(requireNotNull(entry.key), valueOf(entry), kind, old.created) })
            }
            else -> MemoryFormat.replaced(requireNotNull(found.text), found.index, EntryText.line(entry)).encodeToByteArray().also {
                if (it.size > Limits.FILE) return refused(MemoryRefusal.FILE_FULL)
            }
        }
        return MemoryCheck.Ready(
            change, MemoryEffect.Replace(EntryText.written(found.entry), found.spot), found.item.path, EntryText.written(entry),
            found.item.id, found.item.approved, bytes,
        )
    }

    private fun removed(change: MemoryChange, found: Found): MemoryCheck {
        val bytes = if (found.facts != null) {
            FactsFormat.write(found.facts.filterIndexed { index, _ -> index != found.index })
        } else {
            MemoryFormat.removed(requireNotNull(found.text), found.index).encodeToByteArray()
        }
        return MemoryCheck.Ready(
            change, MemoryEffect.Remove(found.spot), found.item.path, EntryText.written(found.entry), found.item.id, found.item.approved, bytes,
        )
    }

    // The first entry in the store's order (only in the item at [path] when it is given) whose key is [text] after
    // `Normalizer`, or, unless [keyOnly], whose written line is [text].
    private fun locate(read: Decoded, text: String, path: String?, keyOnly: Boolean = false): Found? {
        val wanted = text.trim().removePrefix("- ").trim()
        val written = if (keyOnly) null else (EntryText.parse(wanted) as? EntryParse.Entry)?.entry?.let(EntryText::written)
        val key = Normalizer.normalize(wanted)
        val items = read.active().filter { (it.kind == ItemKind.FACTS || it.kind == ItemKind.MEMORY) && (path == null || it.path == path) }
            .sortedWith(compareBy<Item> { it.kind != ItemKind.FACTS }.thenBy { it.path })
        return items.asSequence().flatMap { entries(read, it) }.firstOrNull { found ->
            (written != null && EntryText.written(found.entry) == written) || found.entry.key?.let(Normalizer::normalize) == key
        }
    }

    // Every entry of [item]'s approved revision that Kestrel can read, by its index; none for a file that is "Not used".
    private fun entries(read: Decoded, item: Item): List<Found> {
        val revision = item.approved?.let(read::revision) ?: return emptyList()
        if (item.kind == ItemKind.FACTS) {
            val facts = (FactsFormat.read(revision.content) as? FactsRead.Used)?.facts ?: return emptyList()
            return FactsFormat.entries(facts).mapIndexed { index, entry -> Found(item, entry, index, null, facts) }
        }
        val text = textOf(read, item) ?: return emptyList()
        return MemoryFormat.entryLines(text).mapNotNull { line -> line.entry?.let { Found(item, it, line.index, text, null) } }
    }

    // A memory item's approved text, when Kestrel can use it; null for a file that is "Not used" or no text.
    private fun textOf(read: Decoded, item: Item): String? {
        val revision = item.approved?.let(read::revision) ?: return null
        if (MemoryFormat.read(item.path, revision.content) !is MemoryRead.Used) return null
        return (TextFile.read(revision.content) as? TextRead.Text)?.text
    }

    private fun valueOf(entry: MemoryEntry): String = when (entry) {
        is MemoryEntry.Alias -> entry.value
        is MemoryEntry.Fact -> entry.value
        is MemoryEntry.Note -> entry.text
    }

    private fun refused(reason: MemoryRefusal) = MemoryCheck.Refused(reason)

    override fun toString(): String = "MemoryWriter(${store.context::class.simpleName})"

    private companion object {
        // The path by which the write gate reads one entry as a memory file reads it.
        val PROBE = Layout.memoryFile("entry").also { check(Layout.check(it) is PathCheck.Memory) }

        val LINE_BREAKS = setOf('\n', '\r', '\u0085', '\u2028', '\u2029')
    }
}
