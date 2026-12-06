package dev.kestrel.agent.guidance

import dev.kestrel.agent.memory.Routine

/**
 * One skill as a command pinned it (spec 22.5.2 and 22.6.2; plan 8F): its `SKILL.md` at [path] in [revision], its [name]
 * (its folder's), [description] and [version], whether the model may load it ([modelInvocable]) and the owner may start it
 * with `/` ([userInvocable]), its [body] after the front matter, and the files that it links to that the pin holds and
 * the model may read ([links], in link order). The run redacts the texts once, as they enter. [lastUse] is the time of its
 * last successful use as the command's guidance read it (spec 22.6.2 and 22.8.2; plan 8H), null when it was never used;
 * the index demotes by it. toString prints only lengths and counts.
 */
class PinnedSkill(
    val name: String,
    val path: String,
    val revision: String,
    val description: String,
    val version: String?,
    val modelInvocable: Boolean,
    val userInvocable: Boolean,
    val body: String,
    val links: List<SkillLink>,
    val lastUse: Long? = null,
) {
    override fun toString(): String =
        "PinnedSkill(name=${name.length} chars, description=${description.length} chars, version=${version?.length}, " +
            "modelInvocable=$modelInvocable, userInvocable=$userInvocable, body=${body.length} chars, links=${links.size}, used=${lastUse != null})"
}

/**
 * A file that a pinned skill's `SKILL.md` links to (spec 22.6.2; plan 8F): [file], its path in the skill's folder as the
 * link names it, and the pinned [revision] at [path], the file's path in the store. toString prints only lengths.
 */
class SkillLink(val file: String, val path: String, val revision: String) {
    override fun toString(): String = "SkillLink(file=${file.length} chars)"
}

/** A usable routine as a command pinned it (spec 22.5.2 and 22.6.4; plan 8F): its `routine.json` at [path] in [revision]. */
class PinnedRoutine(val path: String, val revision: String, val routine: Routine) {
    override fun toString(): String = "PinnedRoutine($routine)"
}

/**
 * The routines' writes of a command's context (spec 22.6.4 and section 11.9; plan 8F): the approved routines now, which
 * a new routine's phrasings must not overlap ([approved]); a saved routine, Kestrel's own revision approved at once, whose
 * path [save] returns; and the count of `FINISHED` runs of a task with one signature ([countSignature]).
 */
interface RoutineWrites {
    suspend fun approved(): List<Routine>

    /** Saves [routine] (a routine of the same name gets a new revision) and returns its `routine.json`'s path. */
    suspend fun save(routine: Routine): String

    /** Counts one more `FINISHED` run of a task with [signature] and returns the new count. */
    suspend fun countSignature(signature: String): Int
}

/** The routines of a round without customizations: none, nothing counted, and a save is a fault of its caller. */
object NoRoutineWrites : RoutineWrites {
    override suspend fun approved(): List<Routine> = emptyList()

    override suspend fun save(routine: Routine): String = throw IllegalStateException("A round without customizations saves no routine")

    override suspend fun countSignature(signature: String): Int = 0
}
