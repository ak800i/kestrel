package dev.kestrel.agent.guidance

/**
 * The memory as the run's guidance (spec 22.5.1 and 22.5.5; plan 8E): a memory file without `applyTo` gives its notes
 * to the standing block, and a scoped file gives its effective entries, decoded one per line, to the points where its
 * scope applies, each under the memory's header ([GuidanceKind.MEMORY]). A scoped file's alias or fact whose key an
 * earlier item of the store's order defines is shadowed and never enters (spec 22.3.5), by [MemoryKeys]' one rule of
 * precedence over the whole memory, the `facts` items first. A `facts` item gives no guidance: its aliases and facts enter
 * only when a command names their keys (`TaskMemory.context`).
 */
object MemoryGuidance {
    fun files(memory: List<MemoryFile>): List<InstructionFile> {
        val shadowed = MemoryKeys.shadowed(memory)
        return memory.mapNotNull { file ->
            // A note's decoded form is its text, so a file without applyTo gives its notes as they are.
            val entries = held(file, shadowed).map { file.entries[it] }.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
            InstructionFile(file.path, file.revision, file.name, null, file.applies, entries.joinToString("\n") { it.decoded }, GuidanceKind.MEMORY)
        }
    }

    /**
     * The positions in [file]'s entries of the entries that its guidance holds when it enters (plan 8H, "Changes to the
     * design" 24): a file without `applyTo` its notes, a scoped file its entries that no earlier key of [memory] shadows,
     * and a `facts` item none.
     */
    fun held(file: MemoryFile, memory: List<MemoryFile>): List<Int> = held(file, MemoryKeys.shadowed(memory))

    private fun held(file: MemoryFile, shadowed: Set<Pair<String, Int>>): List<Int> {
        if (file.structured) return emptyList()
        return file.entries.indices.filter { index ->
            when (file.applies) {
                Applies.Always -> file.entries[index] is MemoryEntry.Note
                is Applies.Scoped -> (file.path to index) !in shadowed
                Applies.OnDemand -> false
            }
        }
    }
}
