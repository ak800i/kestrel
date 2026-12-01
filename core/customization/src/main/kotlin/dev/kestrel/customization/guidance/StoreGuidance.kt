package dev.kestrel.customization.guidance

import dev.kestrel.agent.guidance.GuidancePin
import dev.kestrel.agent.guidance.GuidancePort
import dev.kestrel.agent.guidance.InstructionFile
import dev.kestrel.customization.format.InstructionsFormat
import dev.kestrel.customization.format.InstructionsRead
import dev.kestrel.customization.store.CustomizationStore

/**
 * The guidance of one command (spec 22.5.2; main spec 22.10): the instructions files that [pin] names, read from [store]
 * in the store's order, each that Kestrel can use with its decoded body; a file that is "Not used" is left out. It reads
 * the pinned revisions, never the approved ones, so an approval during the command changes nothing of it.
 */
class StoreGuidance(private val store: CustomizationStore, private val pin: GuidancePin) : GuidancePort {
    override suspend fun instructions(): List<InstructionFile> = store.pinned(pin).mapNotNull { (path, revision) ->
        val read = InstructionsFormat.read(path, revision.content) as? InstructionsRead.Used ?: return@mapNotNull null
        InstructionFile(path, revision.id, read.name, read.description, read.applies, read.body)
    }

    override fun toString(): String = "StoreGuidance($pin)"
}
