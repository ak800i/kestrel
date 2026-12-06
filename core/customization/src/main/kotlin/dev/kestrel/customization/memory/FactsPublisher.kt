package dev.kestrel.customization.memory

import dev.kestrel.agent.guidance.MemoryEntry
import dev.kestrel.agent.guidance.MemoryFile
import dev.kestrel.agent.guidance.MemoryKeys
import dev.kestrel.commands.text.Normalizer
import dev.kestrel.customization.format.Layout
import dev.kestrel.customization.format.Limits
import dev.kestrel.customization.gate.WriteGate
import dev.kestrel.customization.store.CustomizationStore
import dev.kestrel.customization.store.Decoded
import dev.kestrel.customization.store.Item
import dev.kestrel.customization.store.ItemKind
import dev.kestrel.customization.store.ItemState
import dev.kestrel.customization.store.LineOrigin
import dev.kestrel.customization.store.Origin
import dev.kestrel.customization.store.Privacy
import dev.kestrel.customization.store.deleteItems

/** A Markdown memory file that "Write to the folder…" would write for a `facts` item: its [path], its [entries] and its size in [bytes]. */
data class PlannedFile(val path: String, val entries: Int, val bytes: Int) {
    override fun toString(): String = "PlannedFile(entries=$entries, bytes=$bytes)"
}

/**
 * Why an entry of a `facts` item stays in it (spec 22.5.6; plan 8F, "Changes to the design" 15): its line would be longer
 * than an entry may be ([TOO_LONG]), the write gate refuses it ([GATE]), or moving it would change which entry a key names
 * ([WINNER]), also when another entry of its key cannot move.
 */
enum class StayReason { TOO_LONG, GATE, WINNER }

/** The entry at [index] of a `facts` item stays in it, for [reason]. */
data class StayingEntry(val index: Int, val reason: StayReason)

/** What "Write to the folder…" would do with a `facts` item's revision: the [files] that it would write, and the entries [staying]. */
data class FactsPlan(val files: List<PlannedFile>, val staying: List<StayingEntry>) {
    override fun toString(): String = "FactsPlan(files=${files.size}, staying=${staying.size})"
}

/** What [FactsPublisher.write] did: it wrote the files at [Done.paths], or the item or the memory around it [Changed] since the plan was shown. */
sealed interface FactsWrite {
    data class Done(val paths: List<String>) : FactsWrite {
        override fun toString(): String = "Done(${paths.size})"
    }

    data object Changed : FactsWrite
}

/**
 * "Write to the folder…" for a `facts` item (spec 22.5.6; plan 8F, "Changes to the design" 15): the entries that a Markdown
 * memory file can hold move into new memory files, Kestrel's own approved revisions that are not private, so that the
 * folder publishes them; the others stay in the private item. [plan] shows what [write] does with a revision, and both run
 * [FactsRule] over one transaction's rows; [write] takes the plan that was shown and commits it only when the rule still
 * makes exactly that plan, so that it commits exactly what the plan showed.
 */
class FactsPublisher(private val store: CustomizationStore) {
    /** What [write] would do with item [item] at its approved revision [approved]; null when that is no longer its revision, or no `facts` item that Kestrel reads. */
    suspend fun plan(item: String, approved: String): FactsPlan? = store.reading { read -> FactsRule.of(read, item, approved, store.gate)?.plan }

    /**
     * Writes the plan [shown] of item [item] in one transaction, while its approved revision is still [approved] and the
     * plan that [FactsRule] makes now is still [shown]: other memory items and free paths may have changed since it was
     * shown, and then nothing is written ([FactsWrite.Changed]), so that the write commits only what the owner saw. Each
     * planned file becomes a new item, Kestrel's own approved revision, and the item keeps only the entries that stay,
     * or is deleted when none stays. A plan without files changes nothing.
     */
    suspend fun write(item: String, approved: String, shown: FactsPlan): FactsWrite = store.writing { write ->
        val planned = FactsRule.of(write.read, item, approved, store.gate)?.takeIf { it.plan == shown } ?: return@writing FactsWrite.Changed
        if (planned.files.isEmpty()) return@writing FactsWrite.Done(emptyList())
        // Plan 8H: the entries that move from the facts item into files stay the owner's.
        planned.files.forEach { write.commit(null, it.path, it.bytes, Origin.Kestrel, Privacy.INHERIT, LineOrigin.OWNER) }
        if (planned.remaining.isEmpty()) {
            check(write.deleteItems(mapOf(item to approved), members = null, fingerprints = emptyMap())) { "The facts item was read in this transaction" }
        } else {
            write.commit(planned.item, planned.item.path, FactsFormat.write(planned.remaining), Origin.Kestrel, Privacy.INHERIT, LineOrigin.OWNER)
        }
        FactsWrite.Done(planned.files.map { it.path })
    }

    override fun toString(): String = "FactsPublisher"
}

/** One file that [FactsRule] lays out: its [path], the [indexes] of the `facts` item's entries that it holds, in order, and its [bytes]. */
internal class LaidFile(val path: String, val indexes: List<Int>, val bytes: ByteArray) {
    override fun toString(): String = "LaidFile(entries=${indexes.size}, bytes=${bytes.size})"
}

/** [FactsRule]'s result for one `facts` [item]: its [plan], the [files] to write and the facts that stay ([remaining]). */
internal class PlannedFacts(val item: Item, val plan: FactsPlan, val files: List<LaidFile>, val remaining: List<StoredFact>) {
    override fun toString(): String = "PlannedFacts($plan)"
}

/**
 * The one rule of which entries of a `facts` item move into Markdown memory files (spec 22.5.6; plan 8F, "Changes to the
 * design" 15), over one transaction's rows:
 * 1. an entry moves only when its line ([EntryText.line]) has at most 1,000 characters and the write gate passes it as a
 *    memory file of that one line, in both its readings; else it stays ([StayReason.TOO_LONG], [StayReason.GATE]);
 * 2. the entries move by key groups, every entry of one normalized key ([Normalizer], as [MemoryKeys.byKey] folds keys) in
 *    the item; a group with an entry that stays stays whole ([StayReason.WINNER]), so that its first entry keeps its place;
 * 3. the moving entries are laid, in the item's order, into files at the first free paths of `memory/owner.md`,
 *    `memory/owner-2.md`, …, at most 64 KB each; when the write gate refuses a file as a whole, the group of the line that
 *    makes it fail stays ([StayReason.GATE]), and the entries are laid out again;
 * 4. the memory that would result (the item without the moving entries, every other memory item, and the new files as
 *    Kestrel reads them, in the store's order) must name, for each key, the same entry as today's ([MemoryKeys.byKey]);
 *    each group whose key would name another stays ([StayReason.WINNER]), and steps 3 and 4 run again. Each round only takes
 *    groups out, so it ends.
 */
internal object FactsRule {
    // A planned file has no revision yet; only its entries take part in the keys' rule.
    private const val PLANNED = ""

    fun of(read: Decoded, item: String, approved: String, gate: WriteGate): PlannedFacts? {
        val found = read.item(item)?.takeIf { it.state == ItemState.ACTIVE && it.kind == ItemKind.FACTS && it.approved == approved } ?: return null
        val revision = read.revision(approved) ?: return null
        val facts = (FactsFormat.read(revision.content) as? FactsRead.Used)?.facts ?: return null
        val entries = FactsFormat.entries(facts)
        val groups = groups(entries)
        val staying = sortedMapOf<Int, StayReason>()
        entries.forEachIndexed { index, entry -> admission(entry, gate)?.let { staying[index] = it } }
        groups.filter { group -> group.any { it in staying } }.forEach { stay(staying, it, StayReason.WINNER) }
        val memory = MemoryFiles.active(read)
        val today = MemoryKeys.byKey(memory.map { it.memory.file() })
        val taken = read.active().map { it.path }.toSet()
        while (true) {
            val moving = entries.indices.filter { it !in staying }
            val files = laidOut(entries, moving, taken)
            val refused = files.firstNotNullOfOrNull { refusedLine(it, entries, gate) }
            if (refused != null) {
                stay(staying, groups.first { refused in it }, StayReason.GATE)
                continue
            }
            val after = MemoryKeys.byKey(resulting(memory, found, moving.toSet(), files))
            val changed = today.filter { (key, entry) -> after[key] != entry }.keys
            val lost = groups.filter { group -> group.any { it in moving && entries[it].key?.let(Normalizer::normalize) in changed } }
            if (lost.isEmpty()) {
                val plan = FactsPlan(files.map { PlannedFile(it.path, it.indexes.size, it.bytes.size) }, staying.map { (index, reason) -> StayingEntry(index, reason) })
                return PlannedFacts(found, plan, files, facts.filterIndexed { index, _ -> index !in moving })
            }
            lost.forEach { stay(staying, it, StayReason.WINNER) }
        }
    }

    // Why [entry] cannot be a line of a Markdown memory file, or null when it can: its line is too long, or the write gate
    // refuses it as a memory file of that one line, in either reading.
    private fun admission(entry: MemoryEntry, gate: WriteGate): StayReason? = when {
        EntryText.written(entry).length > EntryText.LIMIT -> StayReason.TOO_LONG
        !gate.check(Layout.OWNER_MEMORY, markdown(listOf(entry))).passes -> StayReason.GATE
        else -> null
    }

    // The entries' indexes by key group: every entry of one normalized key together, in the item's order; a note alone.
    private fun groups(entries: List<MemoryEntry>): List<List<Int>> {
        val keyed = linkedMapOf<String, MutableList<Int>>()
        val groups = mutableListOf<List<Int>>()
        entries.forEachIndexed { index, entry ->
            val key = entry.key?.let(Normalizer::normalize)
            if (key == null) groups += listOf(index) else keyed.getOrPut(key) { mutableListOf<Int>().also(groups::add) } += index
        }
        return groups
    }

    // [group]'s entries stay for [reason], each that does not stay already.
    private fun stay(staying: MutableMap<Int, StayReason>, group: List<Int>, reason: StayReason) = group.forEach { staying.putIfAbsent(it, reason) }

    // The [moving] entries in files at the first paths of memory/owner.md, memory/owner-2.md, … that no active item has
    // ([taken]), in order, each file at most Limits.FILE bytes; an entry's line always fits an empty file.
    private fun laidOut(entries: List<MemoryEntry>, moving: List<Int>, taken: Set<String>): List<LaidFile> {
        val paths = generateSequence(1) { it + 1 }.map(::ownerPath).filter { it !in taken }.iterator()
        val files = mutableListOf<LaidFile>()
        var lines = mutableListOf<Int>()
        var size = 0
        fun close() {
            if (lines.isNotEmpty()) files += LaidFile(paths.next(), lines, markdown(lines.map(entries::get)))
            lines = mutableListOf()
            size = 0
        }
        for (index in moving) {
            val line = markdown(listOf(entries[index])).size
            if (lines.isNotEmpty() && size + line > Limits.FILE) close()
            lines += index
            size += line
        }
        close()
        return files
    }

    // The entry of [file] whose line makes the write gate refuse the file, or null when the gate passes it: lines that pass
    // one by one may still hold a secret together, such as a code and its keyword on two lines. The file's first lines up
    // to that entry pass and with it fail, found by halving, so that only its group stays and the others still move.
    private fun refusedLine(file: LaidFile, entries: List<MemoryEntry>, gate: WriteGate): Int? {
        fun passes(count: Int) = gate.check(file.path, markdown(file.indexes.take(count).map(entries::get))).passes
        if (gate.check(file.path, file.bytes).passes) return null
        var passing = 1
        var failing = file.indexes.size
        while (failing - passing > 1) {
            val middle = (passing + failing) / 2
            if (passes(middle)) passing = middle else failing = middle
        }
        return file.indexes[failing - 1]
    }

    private fun ownerPath(number: Int): String = if (number == 1) Layout.OWNER_MEMORY else Layout.memoryFile("owner-$number")

    // A Markdown memory file of [entries], one line each, as Kestrel's writer writes an entry.
    private fun markdown(entries: List<MemoryEntry>): ByteArray = entries.joinToString("") { EntryText.line(it) + "\n" }.encodeToByteArray()

    // The memory as it would be after the write, in the store's order: the facts item [item] without the [moving] entries
    // (gone when none stays), every other memory item as it is, and each new file as Kestrel would read it.
    private fun resulting(memory: List<ActiveMemory>, item: Item, moving: Set<Int>, files: List<LaidFile>): List<MemoryFile> {
        val kept = memory.mapNotNull { active ->
            val file = active.memory.file()
            if (active.item.id != item.id) return@mapNotNull file
            val entries = active.memory.entries.filter { it.index !in moving }.map { it.entry }
            if (entries.isEmpty()) null else MemoryFile(file.path, file.revision, file.name, file.applies, file.private, file.structured, entries)
        }
        val written = files.map { laid ->
            val read = MemoryFormat.read(laid.path, laid.bytes) as? MemoryRead.Used ?: error("A planned memory file is one that Kestrel reads")
            MemoryFile(laid.path, PLANNED, read.name, read.applies, private = false, structured = false, entries = read.entries)
        }
        return (kept + written).sortedWith(compareBy(CustomizationStore.ORDER) { it.path })
    }
}
