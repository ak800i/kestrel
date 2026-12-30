package dev.kestrel.customization.memory

import dev.kestrel.agent.guidance.GuidancePin
import dev.kestrel.agent.guidance.MemoryAuthor
import dev.kestrel.agent.guidance.MemoryChange
import dev.kestrel.agent.guidance.MemoryCheck
import dev.kestrel.agent.guidance.MemoryEffect
import dev.kestrel.agent.guidance.MemoryEntry
import dev.kestrel.agent.guidance.MemoryRefusal
import dev.kestrel.agent.guidance.MemorySource
import dev.kestrel.agent.guidance.MemorySpot
import dev.kestrel.agent.guidance.MemoryWrite
import dev.kestrel.agent.guidance.MemoryWrites
import dev.kestrel.commands.text.Normalizer
import dev.kestrel.customization.format.Layout
import dev.kestrel.customization.format.Limits
import dev.kestrel.customization.format.PathCheck
import dev.kestrel.customization.gate.GateResult
import dev.kestrel.customization.gate.WriteGate
import dev.kestrel.customization.store.CustomizationStore
import dev.kestrel.customization.store.Decoded
import dev.kestrel.customization.store.Item
import dev.kestrel.customization.store.ItemState
import dev.kestrel.customization.store.LineOrigin
import dev.kestrel.customization.store.LineSeed
import dev.kestrel.customization.store.Origin
import dev.kestrel.customization.store.OwnWrite
import dev.kestrel.customization.store.Privacy
import dev.kestrel.customization.store.Provenance
import dev.kestrel.customization.store.StoreWrite

/**
 * The owner's memory as Kestrel changes it (spec 22.5.5; D44; plan 8E), for the `memory` tool, Kestrel's own "remember"
 * and "forget", and the Memory tab. [check] reads the store's approved memory now and gives the item's whole new content,
 * what it does ([MemoryEffect]) and where ([MemorySpot]), or the reason why Kestrel's code refuses: an entry is one line,
 * readable, whose written form (with its JSON strings) has at most 1,000 characters and passes the write gate as a one-line
 * memory file (no placeholder; the redactor changes nothing in it or its decoded values), and the file stays within 64 KB.
 * [apply] commits that content only while the item is still what the check read (a compare and set), as Kestrel's own
 * revision or the owner's edit, by the store's one rule of privacy: a new memory file that Kestrel makes is private, and
 * any other revision inherits its item's privacy ([Privacy.INHERIT]); its line is learned only when the model proposed it
 * without the owner asking ([MemorySource.MODEL_PROPOSED]; plan 8H). The model's and Kestrel's own words find an entry
 * ([locate]) by its line or its key, first in the store's order, the `facts` items first, whose entries stay aliases or
 * facts; the owner's own edit ([MemoryChange.Edited]) and the Memory tab's deletion ([MemoryChange.Deleted]) act at their
 * spot, while its item's revision holds.
 */
class MemoryWriter(
    private val store: CustomizationStore,
    private val gate: WriteGate = WriteGate(),
    /** The command that writes, which reads its own changes from then on (spec 22.5.2); null for a write of no command. */
    private val pin: GuidancePin? = null,
) : MemoryWrites {
    override suspend fun check(change: MemoryChange): MemoryCheck = store.reading { read -> checked(read, change) }

    override suspend fun apply(ready: MemoryCheck.Ready, author: MemoryAuthor): MemoryWrite = store.writing { write -> applied(write, ready, author) }

    /**
     * [apply] inside the transaction [write] of another of this module's writers (plan 8H: an accepted memory suggestion),
     * so that the suggestion's answer and its revision are one transaction.
     */
    internal fun applied(write: StoreWrite, ready: MemoryCheck.Ready, author: MemoryAuthor): MemoryWrite {
        val item = ready.item?.let { id -> write.read.item(id)?.takeIf { it.state == ItemState.ACTIVE } }
        val unchanged = if (ready.item == null) write.read.activeAt(ready.path) == null else item != null && item.approved == ready.base && item.path == ready.path
        if (!unchanged) return MemoryWrite.Changed
        // Plan 8E: a memory file that Kestrel makes is private; every other revision inherits its item's privacy, by the
        // store's one rule, so that the owner's memory never becomes a plain file without his explicit publication.
        val privacy = if (item == null && author == MemoryAuthor.KESTREL) Privacy.PRIVATE else Privacy.INHERIT
        val origin = if (author == MemoryAuthor.KESTREL) Origin.Kestrel else Origin.OwnerEditor
        val revision = write.commit(item, ready.path, ready.bytes, origin, privacy, lines(ready)).revision
        // In the write's own transaction, so that the end of Kestrel's process never leaves the one without the other.
        pin?.let { write.read.wrote(it, OwnWrite(ready.base, revision)) }
        return MemoryWrite.Done(ready.path)
    }

    // Plan 8H, "Changes to the design" 4 and 21: the written line is the owner's, unless the model proposed it without his
    // asking, when the new line is learned; the owner's own words, his edits and every removal are his.
    private fun lines(ready: MemoryCheck.Ready): LineOrigin = when (val change = ready.change) {
        is MemoryChange.Add -> by(change.source, ready)
        is MemoryChange.Change -> by(change.source, ready)
        is MemoryChange.Remember, is MemoryChange.Remove, is MemoryChange.Edited, is MemoryChange.Deleted -> LineOrigin.OWNER
    }

    // The new line of [ready] ([MemoryCheck.Ready.shown] is the new entry's written form), learned when the model proposed
    // it, in the canonical form that `ItemLines` reads.
    private fun by(source: MemorySource, ready: MemoryCheck.Ready): LineOrigin = when (source) {
        MemorySource.OWNER_ASKED -> LineOrigin.OWNER
        MemorySource.MODEL_PROPOSED -> LineOrigin.ByLine(Provenance.OWNER, mapOf(EntryText.lineOf(ready.shown) to LineSeed(Provenance.LEARNED)))
    }

    // An entry of an active item's approved revision, as [MemoryFiles] read it: its item, that revision (the file's text or
    // the facts item's facts) and the entry by its index.
    private class Found(val item: Item, val memory: MemoryRevision, val at: IndexedEntry) {
        val entry: MemoryEntry get() = at.entry
        val index: Int get() = at.index
        val spot: MemorySpot get() = MemorySpot(item.path, index, requireNotNull(item.approved))
    }

    /** [check] on the rows [read] of a transaction of another of this module's readers (plan 8H: the memory suggestions). */
    internal fun checked(read: Decoded, change: MemoryChange): MemoryCheck = when (change) {
        is MemoryChange.Add ->
            if (!MemoryChange.FILE_NAME.matches(change.file)) {
                refused(MemoryRefusal.BAD_FILE)
            } else {
                parsed(change.entry) { entry -> added(read, change, Layout.memoryFile(change.file), entry) }
            }
        is MemoryChange.Remember -> remembered(read, change)
        is MemoryChange.Change -> parsed(change.replacement) { entry ->
            val found = locate(read, change.entry)
            when {
                found == null -> refused(MemoryRefusal.NO_SUCH_ENTRY)
                found.entry == entry -> refused(MemoryRefusal.SAME)
                else -> replaced(change, found, entry)
            }
        }
        is MemoryChange.Remove -> locate(read, change.entry)?.let { removed(change, it) } ?: refused(MemoryRefusal.NO_SUCH_ENTRY)
        is MemoryChange.Edited -> parsed(change.entry) { entry -> edited(read, change, entry) }
        is MemoryChange.Deleted -> at(read, change.spot)?.let { removed(change, it) } ?: refused(MemoryRefusal.CHANGED)
    }

    // Kestrel's own "remember that [key] is [value]": a key that the memory has gets its new value where it is, keeping its
    // kind (a replacement, which the question names as a change); else a new fact in memory/owner.md.
    private fun remembered(read: Decoded, change: MemoryChange.Remember): MemoryCheck {
        val key = change.key.trim()
        val value = change.value.trim()
        if (key.isEmpty() || value.isEmpty()) return refused(MemoryRefusal.EMPTY)
        val found = locate(read, key, keyOnly = true)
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

    // The owner's own entry (a question's "Edit…", or the Memory tab): at its spot while its item is unchanged, else added
    // to the memory file at its path, whatever name the layout accepts there.
    private fun edited(read: Decoded, change: MemoryChange.Edited, entry: MemoryEntry): MemoryCheck {
        val spot = change.spot ?: return if (Layout.check(change.path) is PathCheck.Memory) added(read, change, change.path, entry) else refused(MemoryRefusal.BAD_FILE)
        val found = at(read, spot) ?: return refused(MemoryRefusal.CHANGED)
        return if (found.entry == entry) refused(MemoryRefusal.SAME) else replaced(change, found, entry)
    }

    // The entry at [spot], only while its item's approved revision is still the spot's.
    private fun at(read: Decoded, spot: MemorySpot): Found? =
        entries(read).firstOrNull { it.item.path == spot.path && it.item.approved == spot.base && it.index == spot.index }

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
        val text = item?.let { MemoryFiles.active(read).firstOrNull { it.item.id == item.id }?.memory?.text ?: return refused(MemoryRefusal.FILE_NOT_USED) }
        val bytes = MemoryFormat.added(text, EntryText.line(entry)).encodeToByteArray()
        if (bytes.size > Limits.forPath(path)) return refused(MemoryRefusal.FILE_FULL)
        return MemoryCheck.Ready(change, MemoryEffect.Add, path, EntryText.written(entry), item?.id, item?.approved, bytes)
    }

    private fun replaced(change: MemoryChange, found: Found, entry: MemoryEntry): MemoryCheck {
        val facts = found.memory.facts
        val bytes = when {
            facts != null -> {
                val fact = FactsFormat.fact(entry, facts[found.index].created) ?: return refused(MemoryRefusal.STRUCTURED)
                FactsFormat.write(facts.toMutableList().also { it[found.index] = fact })
            }
            else -> MemoryFormat.replaced(requireNotNull(found.memory.text), found.index, EntryText.line(entry)).encodeToByteArray().also {
                if (it.size > Limits.forPath(found.item.path)) return refused(MemoryRefusal.FILE_FULL)
            }
        }
        return MemoryCheck.Ready(
            change, MemoryEffect.Replace(EntryText.written(found.entry), found.spot), found.item.path, EntryText.written(entry),
            found.item.id, found.item.approved, bytes,
        )
    }

    private fun removed(change: MemoryChange, found: Found): MemoryCheck = MemoryCheck.Ready(
        change, MemoryEffect.Remove(found.spot), found.item.path, EntryText.written(found.entry), found.item.id, found.item.approved,
        found.memory.without(setOf(found.index)),
    )

    // The first entry in the store's order whose key is [text] after `Normalizer`, or, unless [keyOnly], whose written line
    // is [text]: the model's and Kestrel's own words, never the Memory tab's, which acts at a spot.
    private fun locate(read: Decoded, text: String, keyOnly: Boolean = false): Found? {
        val wanted = text.trim().removePrefix("- ").trim()
        val written = if (keyOnly) null else (EntryText.parse(wanted) as? EntryParse.Entry)?.entry?.let(EntryText::written)
        val key = Normalizer.normalize(wanted)
        return entries(read).firstOrNull { found ->
            (written != null && EntryText.written(found.entry) == written) || found.entry.key?.let(Normalizer::normalize) == key
        }
    }

    // Every entry of the active memory in the store's order, by [MemoryFiles]' one rule; none of a file that is "Not used".
    private fun entries(read: Decoded): Sequence<Found> =
        MemoryFiles.active(read).asSequence().flatMap { active -> active.memory.entries.map { Found(active.item, active.memory, it) } }

    private fun refused(reason: MemoryRefusal) = MemoryCheck.Refused(reason)

    override fun toString(): String = "MemoryWriter(${store.context::class.simpleName})"

    private companion object {
        // The path by which the write gate reads one entry as a memory file reads it.
        val PROBE = Layout.memoryFile("entry").also { check(Layout.check(it) is PathCheck.Memory) }

        val LINE_BREAKS = setOf('\n', '\r', '\u0085', '\u2028', '\u2029')
    }
}
