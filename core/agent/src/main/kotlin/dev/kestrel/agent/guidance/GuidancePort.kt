package dev.kestrel.agent.guidance

import kotlinx.serialization.Serializable

/**
 * The owner's approved instructions as one command pinned them (spec 22.5; plan 8C), which `:core:customization`'s
 * `StoreGuidance` gives from the command's pin and `:app` binds per round. A pending candidate never reaches it (D39). It
 * grows with each domain's plan: memory with 8E, skills and routines with 8F (main spec 22.10).
 */
interface GuidancePort {
    val routes: RouteMemory? get() = null

    /**
     * Every pinned instructions file that Kestrel can use, in the store's order (`instructions/kestrel-instructions.md`
     * first, then by path), each with its decoded text and its last successful use (plan 8H); files that are "Not used"
     * are left out.
     */
    suspend fun instructions(): List<InstructionFile>

    /**
     * Every pinned memory item that Kestrel can use (spec 22.5.5; plan 8E), in the store's order: the `facts` items first,
     * then the memory files by path; a file that is "Not used" is left out. The changes that the command itself made through
     * [writes] are in it from then on, also in its later rounds (spec 22.5.2).
     */
    suspend fun memory(): List<MemoryFile>

    /** The memory's changes, checked by Kestrel's code and made after the owner's yes (spec 22.5.5; plan 8E). */
    val writes: MemoryWrites

    /**
     * The learning loop of the command's context (spec 22.5.7; plan 8E): [NoLearning] in an evaluation session, unless
     * its debug-only learning switch is on.
     */
    val learning: Learning

    /**
     * Where the run's use goes at its end (spec 22.8.2; plan 8H): the store of the command's context counts it, or
     * [NoUses] in a context whose learning loop is off (spec 22.8.3).
     */
    val uses: UseRecorder

    /**
     * Every pinned skill that Kestrel can use (spec 22.5.2 and 22.6.2; plan 8F), in the store's order, each with the files
     * that its `SKILL.md` links to that the pin holds and the model may read, and its last successful use (plan 8H); a
     * `SKILL.md` that is "Not used" is left out.
     */
    suspend fun skills(): List<PinnedSkill>

    /**
     * The decoded text of a pinned skill's file [link] as a prompt reads it (spec 22.3.3 and 22.6.2; plan 8F), the text that
     * the write gate reads too, so that no escape hides a secret from the run's redactor; null when the pin does not hold
     * it or the model may not read it.
     */
    suspend fun skillFile(link: SkillLink): String?

    /** Every pinned routine that Kestrel can use (spec 22.5.2 and 22.6.4; plan 8F), in the store's order. */
    suspend fun routines(): List<PinnedRoutine>

    /** The routines' writes of the command's context (spec 22.6.4; plan 8F). */
    val routineWrites: RoutineWrites
}

/** The guidance of a round without customizations: "save that as", the stand-in round and tests. */
object NoGuidance : GuidancePort {
    override suspend fun instructions(): List<InstructionFile> = emptyList()

    override suspend fun memory(): List<MemoryFile> = emptyList()

    override val writes: MemoryWrites get() = NoMemoryWrites

    override val learning: Learning get() = NoLearning

    override val uses: UseRecorder get() = NoUses

    override suspend fun skills(): List<PinnedSkill> = emptyList()

    override suspend fun skillFile(link: SkillLink): String? = null

    override suspend fun routines(): List<PinnedRoutine> = emptyList()

    override val routineWrites: RoutineWrites get() = NoRoutineWrites
}

/** Which header a pinned file enters a request under (spec 22.5.4): the owner's instructions, or his memory. */
enum class GuidanceKind { INSTRUCTIONS, MEMORY }

/**
 * One pinned instructions file (spec 22.3.5 and 22.5.3): its [path] and [revision], its [name] (the front matter's, or
 * the file's name), its [description], where it [applies], and its [text]: the body without front matter, decoded (spec
 * 22.3.3), which the run redacts once as it enters. [lastUse] is the time of its last successful use as the command's
 * guidance read it (spec 22.6.2 and 22.8.2; plan 8H), null when it was never used; the index demotes by it. toString
 * prints only kinds and lengths.
 */
class InstructionFile(
    val path: String,
    val revision: String,
    val name: String,
    val description: String?,
    val applies: Applies,
    val text: String,
    /** A memory file's guidance enters under the memory's header (plan 8E); an instructions file under the instructions'. */
    val kind: GuidanceKind = GuidanceKind.INSTRUCTIONS,
    val lastUse: Long? = null,
) {
    val reference: GuidanceReference get() = GuidanceReference(path, revision)

    override fun toString(): String =
        "InstructionFile(path=${path.length} chars, name=${name.length} chars, description=${description?.length}, applies=$applies, " +
            "text=${text.length} chars, used=${lastUse != null})"
}

/** Where a file applies (spec 22.5.3): always (`applyTo: '**'`), in its scopes, or on demand through `skill`. */
sealed interface Applies {
    data object Always : Applies

    data class Scoped(val scopes: List<GuidanceScope>) : Applies {
        override fun toString(): String = "Scoped(${scopes.size})"
    }

    data object OnDemand : Applies
}

/** A file that entered a request, by its path and revision (spec 22.2.1's references). toString prints only lengths. */
@Serializable
data class GuidanceReference(val path: String, val revision: String) {
    override fun toString(): String = "GuidanceReference(path=${path.length} chars)"
}
