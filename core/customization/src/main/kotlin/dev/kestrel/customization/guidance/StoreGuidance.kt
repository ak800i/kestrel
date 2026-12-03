package dev.kestrel.customization.guidance

import dev.kestrel.agent.guidance.CustomizationContext
import dev.kestrel.agent.guidance.GuidancePin
import dev.kestrel.agent.guidance.GuidancePort
import dev.kestrel.agent.guidance.InstructionFile
import dev.kestrel.agent.guidance.Learning
import dev.kestrel.agent.guidance.MemoryFile
import dev.kestrel.agent.guidance.MemoryWrites
import dev.kestrel.agent.guidance.NoLearning
import dev.kestrel.customization.format.InstructionsFormat
import dev.kestrel.customization.format.InstructionsRead
import dev.kestrel.customization.memory.MemoryWriter
import dev.kestrel.customization.routes.SuggestionDesk
import dev.kestrel.customization.store.CustomizationStore

/**
 * The guidance of one command (spec 22.5.2; main spec 22.10): the instructions files and the memory that [pin] names, read
 * from [store] in the store's order, each instructions file that Kestrel can use with its decoded body; a file that is "Not
 * used" is left out. [instructions] and [memory] read the pinned revisions, never the approved ones, so an approval during
 * the command changes nothing of what the command reads. [writes] is the memory's writer (spec 22.5.5), which checks a
 * change against the approved memory and commits it only by a compare and set on what its question showed.
 */
class StoreGuidance(
    private val store: CustomizationStore,
    private val pin: GuidancePin,
    /**
     * Whether this command's verified routes go to the learning loop (spec 22.8.3: the owner's context; an evaluation
     * session only by a debug build's switch; plan 8E).
     */
    learns: Boolean = pin.context == CustomizationContext.Owner,
) : GuidancePort {
    override suspend fun instructions(): List<InstructionFile> = store.pinned(pin).mapNotNull { (path, revision) ->
        val read = InstructionsFormat.read(path, revision.content) as? InstructionsRead.Used ?: return@mapNotNull null
        InstructionFile(path, revision.id, read.name, read.description, read.applies, read.body)
    }

    override suspend fun memory(): List<MemoryFile> = store.pinnedMemory(pin)

    override val writes: MemoryWrites = MemoryWriter(store)

    // Spec 22.8.3: the learning loop is off in the Evaluation context, unless a debug build's switch turned it on (plan 8E).
    override val learning: Learning = if (learns) SuggestionDesk(store) else NoLearning

    override fun toString(): String = "StoreGuidance($pin)"
}
