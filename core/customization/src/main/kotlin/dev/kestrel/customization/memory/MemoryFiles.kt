package dev.kestrel.customization.memory

import dev.kestrel.agent.guidance.Applies
import dev.kestrel.agent.guidance.MemoryEntry
import dev.kestrel.agent.guidance.MemoryFile
import dev.kestrel.customization.format.Layout
import dev.kestrel.customization.format.PathCheck
import dev.kestrel.customization.store.CustomizationStore
import dev.kestrel.customization.store.Decoded
import dev.kestrel.customization.store.Item
import dev.kestrel.customization.store.ItemRead
import dev.kestrel.customization.store.Revision

/**
 * One entry of a memory revision by its [index]: its line's among a memory file's text lines, or its fact's in a `facts`
 * item, which a `MemorySpot` names. toString prints only the index and the entry's kind and lengths.
 */
class IndexedEntry(val index: Int, val entry: MemoryEntry) {
    override fun toString(): String = "IndexedEntry(index=$index, entry=$entry)"
}

/**
 * A memory revision that Kestrel can use, read by [MemoryFiles]' one rule (plan 8E): its [path], [name] and where it
 * [applies], its [entries] by their index, and the content that an edit changes: a memory file's [text], or a `facts`
 * item's [facts]. toString prints only kinds and counts.
 */
internal class MemoryRevision(
    val path: String,
    val revision: Revision,
    val name: String,
    val applies: Applies,
    val entries: List<IndexedEntry>,
    val text: String?,
    val facts: List<StoredFact>?,
) {
    val structured: Boolean get() = facts != null

    fun file(): MemoryFile = MemoryFile(path, revision.id, name, applies, revision.private, structured, entries.map { it.entry })

    /**
     * This revision's content without its entries at [indices] (each an [IndexedEntry.index]), every other line or fact
     * as it is: the one rule of an entry's removal, which the memory's writer and the learning loop's expiry share (plan 8H).
     */
    fun without(indices: Set<Int>): ByteArray = facts?.let { all -> FactsFormat.write(all.filterIndexed { index, _ -> index !in indices }) }
        ?: indices.sortedDescending().fold(requireNotNull(text)) { text, index -> MemoryFormat.removed(text, index) }.encodeToByteArray()

    /**
     * This revision's content with [entry] after its last entry, by [MemoryFormat.added] in a memory file, or as a new fact
     * saved at [created] in a `facts` item, which holds no note (null); the learning loop's "Put back" (plan 8H).
     */
    fun with(entry: MemoryEntry, created: Long): ByteArray? = when (val all = facts) {
        null -> MemoryFormat.added(text, EntryText.line(entry)).encodeToByteArray()
        else -> FactsFormat.fact(entry, created)?.let { FactsFormat.write(all + it) }
    }

    override fun toString(): String = "MemoryRevision(structured=$structured, entries=${entries.size})"
}

/** An active memory item with its approved revision, read by [MemoryFiles]' one rule. */
internal class ActiveMemory(val item: Item, val memory: MemoryRevision) {
    override fun toString(): String = "ActiveMemory($memory)"
}

/**
 * The memory as a command, the Memory tab and the memory's writer read it (spec 22.3.5 and 22.5.5; plan 8E): the one rule
 * of which revisions are memory, of their entries by index, and of their order, the store's ([CustomizationStore.ORDER]:
 * the structured `facts` items first, then the memory files by path); a file that Kestrel cannot use is left out. Which
 * of two definitions of a key counts is `MemoryKeys`' rule (Task 1), which the run and the screen share.
 */
object MemoryFiles {
    /** The memory items of [revisions] (each at the path that it was made at), given and kept in the store's order, as a pin's are. */
    fun of(revisions: List<Pair<String, Revision>>): List<MemoryFile> = revisions.mapNotNull { (path, revision) -> revision(path, revision)?.file() }

    /**
     * The entries of an item's revision as Kestrel reads it ([ItemRead]), each by the index that its spot names, for the
     * Memory tab (Task 12's review M2 of plan 8E); none for a read that Kestrel cannot use or that is no memory.
     */
    fun entries(read: ItemRead): List<IndexedEntry> = when (read) {
        is ItemRead.Memory -> (read.read as? MemoryRead.Used)?.let(::indexed).orEmpty()
        is ItemRead.Facts -> (read.read as? FactsRead.Used)?.facts?.let(::indexed).orEmpty()
        is ItemRead.Instructions, is ItemRead.Skill, is ItemRead.Routine, is ItemRead.SkillFile -> emptyList()
    }

    /** The active memory items of [read], each with its approved revision read, in the store's order. */
    internal fun active(read: Decoded): List<ActiveMemory> = read.active().sortedWith(compareBy(CustomizationStore.ORDER) { it.path }).mapNotNull { item ->
        item.approved?.let(read::revision)?.let { revision(item.path, it) }?.let { ActiveMemory(item, it) }
    }

    /** [revision] at [path] as memory: a `facts` item's facts, or a memory file's entry lines; null for any other revision. */
    internal fun revision(path: String, revision: Revision): MemoryRevision? {
        Layout.factsName(path)?.let { name ->
            val facts = (FactsFormat.read(revision.content) as? FactsRead.Used)?.facts ?: return null
            return MemoryRevision(path, revision, name, Applies.Always, indexed(facts), text = null, facts = facts)
        }
        if (Layout.check(path) !is PathCheck.Memory) return null
        val read = MemoryFormat.read(path, revision.content) as? MemoryRead.Used ?: return null
        return MemoryRevision(path, revision, read.name, read.applies, indexed(read), text = read.text, facts = null)
    }

    // The one rule of an entry's index: its line's in a memory file, its fact's in a `facts` item.
    private fun indexed(read: MemoryRead.Used): List<IndexedEntry> = read.lines.mapNotNull { line -> line.entry?.let { IndexedEntry(line.index, it) } }

    private fun indexed(facts: List<StoredFact>): List<IndexedEntry> = FactsFormat.entries(facts).mapIndexed(::IndexedEntry)
}
