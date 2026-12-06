package dev.kestrel.customization.guidance

import dev.kestrel.agent.guidance.GuidancePin
import dev.kestrel.agent.guidance.GuidancePort
import dev.kestrel.agent.guidance.InstructionFile
import dev.kestrel.agent.guidance.Learning
import dev.kestrel.agent.guidance.MemoryFile
import dev.kestrel.agent.guidance.MemoryWrites
import dev.kestrel.agent.guidance.NoLearning
import dev.kestrel.agent.guidance.NoUses
import dev.kestrel.agent.guidance.PinnedRoutine
import dev.kestrel.agent.guidance.PinnedSkill
import dev.kestrel.agent.guidance.RoutineWrites
import dev.kestrel.agent.guidance.SkillLink
import dev.kestrel.agent.guidance.UseRecorder
import dev.kestrel.customization.format.InstructionsFormat
import dev.kestrel.customization.format.InstructionsRead
import dev.kestrel.customization.format.RoutineRead
import dev.kestrel.customization.format.SkillFileText
import dev.kestrel.customization.format.SkillRead
import dev.kestrel.customization.learning.LearningScope
import dev.kestrel.customization.learning.UseLedger
import dev.kestrel.customization.memory.MemoryWriter
import dev.kestrel.customization.routes.SuggestionDesk
import dev.kestrel.customization.store.CustomizationStore
import dev.kestrel.customization.store.ItemRead
import dev.kestrel.customization.store.Revision
import dev.kestrel.customization.store.UseRows

/**
 * The guidance of one command (spec 22.5.2; main spec 22.10): the instructions files, the memory, the skills and the
 * routines that [pin] names, read from [store] in the store's order, each file that Kestrel can use with its decoded
 * text; a file that is "Not used" is left out. Every read reads the pinned revisions, never the approved ones, so an
 * approval during the command changes nothing of what the command reads, and a skill's links resolve against the pin
 * (plan 8F). [writes] is the memory's writer (spec 22.5.5), which checks a change against the approved memory and commits
 * it only by a compare and set on what its question showed; [routineWrites] are the store's routines (spec 22.6.4).
 * [uses] records the run's use in the store ([UseLedger]) unless the learning loop is [LearningScope.OFF], and
 * [routines] leaves out a routine that its own replays turned off (spec 22.8.2; plan 8H). [instructions] and [skills] give
 * each item's last successful use as its usage holds it when they read it, by which the skills index demotes (spec 22.6.2;
 * plan 8H).
 */
class StoreGuidance(
    private val store: CustomizationStore,
    private val pin: GuidancePin,
    /**
     * How far the learning loop runs for this command (spec 22.8 and 22.8.3; plan 8H, "Changes to the design" 17): the
     * caller's space says it, by its one rule.
     */
    scope: LearningScope,
) : GuidancePort {
    override suspend fun instructions(): List<InstructionFile> {
        val pinned = store.pinned(pin)
        val lastUses = lastUses()
        return pinned.mapNotNull { (path, revision) ->
            val read = InstructionsFormat.read(path, revision.content) as? InstructionsRead.Used ?: return@mapNotNull null
            InstructionFile(path, revision.id, read.name, read.description, read.applies, read.body, lastUse = lastUses[revision.item])
        }
    }

    override suspend fun memory(): List<MemoryFile> = store.pinnedMemory(pin)

    override val writes: MemoryWrites = MemoryWriter(store)

    // Spec 22.8.3: the learning loop is off in the Evaluation context, unless a debug build's switch turned it on (plan 8E);
    // only the full scope suggests, and every scope but OFF counts the runs' uses (plan 8H).
    override val learning: Learning = if (scope == LearningScope.FULL) SuggestionDesk(store) else NoLearning

    override val uses: UseRecorder = if (scope == LearningScope.OFF) NoUses else UseLedger(store, scope)

    // Spec 22.6.2 (plan 8F): a skill's links are the files of its folder that the pin holds and the model may read, in
    // link order; a link to a file that the pin does not hold, or that is not loadable, is left out.
    override suspend fun skills(): List<PinnedSkill> {
        val pinned = store.pinned(pin)
        val byPath = pinned.toMap()
        val lastUses = lastUses()
        return pinned.mapNotNull { (path, revision) ->
            val used = (ItemRead.of(path, revision.content) as? ItemRead.Skill)?.read as? SkillRead.Used ?: return@mapNotNull null
            val folder = path.substringBeforeLast('/') + "/"
            val links = used.links.mapNotNull { file -> byPath[folder + file]?.let { link(file, folder + file, it) } }
            val head = used.head
            PinnedSkill(
                head.name, path, revision.id, head.description, head.version, head.modelInvocable, head.userInvocable, used.body, links,
                lastUses[revision.item],
            )
        }
    }

    // Spec 22.3.3 (plan 8F, fix 93): the file's decoded text, which the gate reads too, so that no escape hides a secret
    // from the redactor that runs where it enters the run.
    override suspend fun skillFile(link: SkillLink): String? =
        store.pinnedRevision(pin, link.revision)?.takeIf { it.path == link.path }?.let { SkillFileText.of(link.file, it.content) }

    // Spec 22.8.2 (plan 8H, decision 9): a routine that its own replays turned off is left out by its state now, not at the
    // pin, so that its turning off protects every later round of the command.
    override suspend fun routines(): List<PinnedRoutine> {
        val pinned = store.pinned(pin)
        val off = store.reading { UseRows.off(it.tables) }
        return pinned.mapNotNull { (path, revision) ->
            if (revision.item in off) return@mapNotNull null
            val used = (ItemRead.of(path, revision.content) as? ItemRead.Routine)?.read as? RoutineRead.Used ?: return@mapNotNull null
            PinnedRoutine(path, revision.id, used.routine)
        }
    }

    override val routineWrites: RoutineWrites = store.skills.routineWrites

    // A linked [file] of a skill at [path] in the pin's [revision], when the model may read it.
    private fun link(file: String, path: String, revision: Revision): SkillLink? =
        SkillLink(file, path, revision.id).takeIf { (ItemRead.of(path, revision.content) as? ItemRead.SkillFile)?.loadable == true }

    // Spec 22.6.2 and 22.8.2 (plan 8H, "Changes to the design" 11 and 12): the time of each item's last successful use, by
    // its id, read now: a usage row's stamp is a use's only when it has uses, else its creation's or its first stamp's.
    // Uses are recorded only at a run's end, so one run's index never changes while it runs.
    private suspend fun lastUses(): Map<String, Long> = store.reading { UseRows.items(it.tables) }.values
        .mapNotNull { usage -> usage.since?.takeIf { usage.uses > 0 }?.let { usage.of to it.time } }
        .toMap()

    override fun toString(): String = "StoreGuidance($pin)"
}
