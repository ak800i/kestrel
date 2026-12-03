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
        return memory.filterNot { it.structured }.mapNotNull { file ->
            when (file.applies) {
                Applies.Always -> file.entries.filterIsInstance<MemoryEntry.Note>().takeIf { it.isNotEmpty() }?.let { notes ->
                    InstructionFile(file.path, file.revision, file.name, null, Applies.Always, notes.joinToString("\n") { it.text }, GuidanceKind.MEMORY)
                }
                is Applies.Scoped -> file.entries.filterIndexed { index, _ -> (file.path to index) !in shadowed }.takeIf { it.isNotEmpty() }?.let { entries ->
                    InstructionFile(file.path, file.revision, file.name, null, file.applies, entries.joinToString("\n") { it.decoded }, GuidanceKind.MEMORY)
                }
                Applies.OnDemand -> null
            }
        }
    }
}
