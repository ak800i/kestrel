package dev.kestrel.customization.memory

import dev.kestrel.agent.guidance.Applies
import dev.kestrel.agent.guidance.MemoryFile
import dev.kestrel.customization.format.Layout
import dev.kestrel.customization.format.PathCheck
import dev.kestrel.customization.store.Revision

/**
 * The memory as a command or the Memory tab reads it (spec 22.3.5 and 22.5.5; plan 8E), in the store's order: the
 * structured `facts` items first, then the memory files by path; a file that Kestrel cannot use is left out. Which of two
 * definitions of a key counts is `MemoryKeys`' rule (Task 1), which the run and the screen share.
 */
object MemoryFiles {
    /** The memory items of [revisions] (each at the path that it was made at), in the store's order. */
    fun of(revisions: List<Pair<String, Revision>>): List<MemoryFile> = revisions
        .mapNotNull { (path, revision) -> file(path, revision) }
        .sortedWith(compareBy<MemoryFile> { !it.structured }.thenBy { it.path })

    private fun file(path: String, revision: Revision): MemoryFile? {
        Layout.factsName(path)?.let { name ->
            val read = FactsFormat.read(revision.content) as? FactsRead.Used ?: return null
            return MemoryFile(path, revision.id, name, Applies.Always, revision.private, structured = true, entries = FactsFormat.entries(read.facts))
        }
        if (Layout.check(path) !is PathCheck.Memory) return null
        val read = MemoryFormat.read(path, revision.content) as? MemoryRead.Used ?: return null
        return MemoryFile(path, revision.id, read.name, read.applies, revision.private, structured = false, entries = read.entries)
    }
}
