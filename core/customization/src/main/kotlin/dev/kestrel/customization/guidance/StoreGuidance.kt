package dev.kestrel.customization.guidance

import dev.kestrel.agent.guidance.GuidancePin
import dev.kestrel.agent.guidance.GuidancePort
import dev.kestrel.agent.guidance.InstructionFile
import dev.kestrel.agent.guidance.Learning
import dev.kestrel.agent.guidance.MemoryFile
import dev.kestrel.agent.guidance.MemoryWrites
import dev.kestrel.agent.guidance.NoLearning
import dev.kestrel.agent.guidance.PinnedRoutine
import dev.kestrel.agent.guidance.PinnedSkill
import dev.kestrel.agent.guidance.RoutineWrites
import dev.kestrel.agent.guidance.SkillLink
import dev.kestrel.agent.memory.Routine
import dev.kestrel.customization.format.InstructionsFormat
import dev.kestrel.customization.format.InstructionsRead
import dev.kestrel.customization.format.RoutineRead
import dev.kestrel.customization.format.SkillRead
import dev.kestrel.customization.format.TextFile
import dev.kestrel.customization.format.TextRead
import dev.kestrel.customization.memory.MemoryWriter
import dev.kestrel.customization.routes.SuggestionDesk
import dev.kestrel.customization.skills.SkillOperations
import dev.kestrel.customization.store.CustomizationStore
import dev.kestrel.customization.store.ItemRead
import dev.kestrel.customization.store.Revision

/**
 * The guidance of one command (spec 22.5.2; main spec 22.10): the instructions files, the memory, the skills and the
 * routines that [pin] names, read from [store] in the store's order, each file that Kestrel can use with its decoded
 * text; a file that is "Not used" is left out. Every read reads the pinned revisions, never the approved ones, so an
 * approval during the command changes nothing of what the command reads, and a skill's links resolve against the pin
 * (plan 8F). [writes] is the memory's writer (spec 22.5.5), which checks a change against the approved memory and commits
 * it only by a compare and set on what its question showed; [routineWrites] are the store's routines (spec 22.6.4).
 */
class StoreGuidance(
    private val store: CustomizationStore,
    private val pin: GuidancePin,
    /**
     * Whether this command's verified routes go to the learning loop (spec 22.8.3; plan 8E): the caller's space says it,
     * by its one rule (the owner's context; an evaluation session only by a debug build's switch).
     */
    learns: Boolean,
) : GuidancePort {
    override suspend fun instructions(): List<InstructionFile> = store.pinned(pin).mapNotNull { (path, revision) ->
        val read = InstructionsFormat.read(path, revision.content) as? InstructionsRead.Used ?: return@mapNotNull null
        InstructionFile(path, revision.id, read.name, read.description, read.applies, read.body)
    }

    override suspend fun memory(): List<MemoryFile> = store.pinnedMemory(pin)

    override val writes: MemoryWrites = MemoryWriter(store)

    // Spec 22.8.3: the learning loop is off in the Evaluation context, unless a debug build's switch turned it on (plan 8E).
    override val learning: Learning = if (learns) SuggestionDesk(store) else NoLearning

    // Spec 22.6.2 (plan 8F): a skill's links are the files of its folder that the pin holds and the model may read, in
    // link order; a link to a file that the pin does not hold, or that is not loadable, is left out.
    override suspend fun skills(): List<PinnedSkill> {
        val pinned = store.pinned(pin)
        val byPath = pinned.toMap()
        return pinned.mapNotNull { (path, revision) ->
            val used = (ItemRead.of(path, revision.content) as? ItemRead.Skill)?.read as? SkillRead.Used ?: return@mapNotNull null
            val folder = path.substringBeforeLast('/') + "/"
            val links = used.links.mapNotNull { file -> byPath[folder + file]?.let { link(file, folder + file, it) } }
            val head = used.head
            PinnedSkill(head.name, path, revision.id, head.description, head.version, head.modelInvocable, head.userInvocable, used.body, links)
        }
    }

    override suspend fun skillFile(link: SkillLink): String? =
        store.pinnedRevision(pin, link.revision)?.takeIf { it.path == link.path }?.let { (TextFile.read(it.content) as? TextRead.Text)?.text }

    override suspend fun routines(): List<PinnedRoutine> = store.pinned(pin).mapNotNull { (path, revision) ->
        val used = (ItemRead.of(path, revision.content) as? ItemRead.Routine)?.read as? RoutineRead.Used ?: return@mapNotNull null
        PinnedRoutine(path, revision.id, used.routine)
    }

    override val routineWrites: RoutineWrites = StoreRoutineWrites(store.skills)

    // A linked [file] of a skill at [path] in the pin's [revision], when the model may read it.
    private fun link(file: String, path: String, revision: Revision): SkillLink? =
        SkillLink(file, path, revision.id).takeIf { (ItemRead.of(path, revision.content) as? ItemRead.SkillFile)?.loadable == true }

    override fun toString(): String = "StoreGuidance($pin)"

    // The store's routines as the agent's port (plan 8F).
    private class StoreRoutineWrites(private val skills: SkillOperations) : RoutineWrites {
        override suspend fun approved(): List<Routine> = skills.approvedRoutines()

        override suspend fun save(routine: Routine): String = skills.saveRoutine(routine)

        override suspend fun countSignature(signature: String): Int = skills.countSignature(signature)

        override fun toString(): String = "StoreRoutineWrites"
    }
}
