package dev.kestrel.customization.memory

import dev.kestrel.agent.guidance.MemoryEntry
import dev.kestrel.agent.guidance.MemoryFile
import dev.kestrel.customization.store.CustomizationStore
import dev.kestrel.customization.store.Revision

/**
 * The memory that a command reads once it changed it itself (spec 22.5.2): the revisions that it pinned, with only its own
 * changes on top. Its write is made on the approved memory of that moment, which can hold changes from elsewhere, so a
 * write counts by the entries that it added and removed, never by its whole revision.
 */
internal object OwnChanges {
    /** The command's write that made [revision] of [base], the item's approved revision until then; null for a new file. */
    class Made(val base: Revision?, val revision: Revision)

    // An entry as the command reads it, with its place in the pinned revision; none for the command's own.
    private class Seen(val entry: MemoryEntry, val place: Int?)

    private class View(val item: String, val file: MemoryFile, val entries: MutableList<Seen>) {
        fun change(removed: List<MemoryEntry>, added: List<MemoryEntry>) {
            var at = entries.size
            for (entry in removed) {
                val index = entries.indexOfFirst { it.entry == entry }
                if (index < 0) continue
                entries.removeAt(index)
                at = index
            }
            entries.addAll(at.coerceAtMost(entries.size), added.map { Seen(it, null) })
        }

        fun read() = MemoryFile(file.path, file.revision, file.name, file.applies, file.private, file.structured, entries.map { it.entry }, entries.map { it.place })
    }

    /** [pinned]'s memory, each revision at the path that it was made at, with the changes of [own], oldest first, in the store's order. */
    fun on(pinned: List<Pair<String, Revision>>, own: List<Made>): List<MemoryFile> {
        val views = pinned.mapNotNullTo(mutableListOf()) { (path, revision) ->
            MemoryFiles.revision(path, revision)?.file()?.let { file -> View(revision.item, file, file.entries.mapIndexedTo(mutableListOf(), ::seen)) }
        }
        for (made in own) {
            val after = MemoryFiles.revision(made.revision.path, made.revision)?.file() ?: continue
            val before = made.base?.let { MemoryFiles.revision(it.path, it) }?.file()?.entries.orEmpty()
            val added = without(after.entries, before)
            // A file that the pin does not hold is the command's only by the entries that it put there.
            val view = views.firstOrNull { it.item == made.revision.item }
                ?: View(made.revision.item, after, mutableListOf()).takeIf { added.isNotEmpty() }?.also { views += it } ?: continue
            view.change(without(before, after.entries), added)
        }
        return views.map { it.read() }.sortedWith(compareBy(CustomizationStore.ORDER) { it.path })
    }

    private fun seen(index: Int, entry: MemoryEntry) = Seen(entry, index)

    // The entries of [entries] beyond those of [others], each as often as it is there more often.
    private fun without(entries: List<MemoryEntry>, others: List<MemoryEntry>): List<MemoryEntry> {
        val left = others.toMutableList()
        return entries.filterNot(left::remove)
    }
}
