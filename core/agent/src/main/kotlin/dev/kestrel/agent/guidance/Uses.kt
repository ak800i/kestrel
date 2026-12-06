package dev.kestrel.agent.guidance

/**
 * How a run ended for the learning loop (spec 22.8.2; plan 8H, "Changes to the design" 6), set where the run ends, by a
 * fixed word: a `finish` whose completion check passed ([VERIFIED]), a routine's replay that finished the task
 * ([REPLAYED]), a failure by the agent's own course ([AGENT_FAILED]: the model's `fail`, a finish that could not be
 * verified, or stuck by the escalation), or an end outside it ([OUTSIDE]), which counts nothing.
 */
enum class RunCourse(val wire: String) {
    VERIFIED("verified"),
    REPLAYED("replayed"),
    AGENT_FAILED("agent-failed"),
    OUTSIDE("outside"),
}

/**
 * A memory entry that was present in a run (spec 22.8.2; plan 8H, decision 24): the entry at position [index] of
 * `MemoryFile.entries` of the pinned memory item [path] at [revision]. toString prints only the index.
 */
class EntryUse(val path: String, val revision: String, val index: Int) {
    override fun toString(): String = "EntryUse(index=$index)"
}

/** How a routine's replay ended for its own count (spec 22.8.2 and 11.9; plan 8H, decision 9). */
sealed interface ReplayOutcome {
    /** The replay finished the task: a successful use of the routine. */
    data object Replayed : ReplayOutcome

    /** The replay failed at its own [step] (1-based), by the routine's own fault: one of its failures in a row. */
    data class FailedAtOwnStep(val step: Int) : ReplayOutcome

    /** The replay ended for a reason that is not the routine's (a pause, a safety rule, the owner): it counts nothing. */
    data object NotCounted : ReplayOutcome
}

/** The routine that a run replayed (plan 8H): its pinned `routine.json` at [path] and [revision], and how the replay ended. toString prints only the outcome. */
class RoutineUse(val path: String, val revision: String, val outcome: ReplayOutcome) {
    override fun toString(): String = "RoutineUse($outcome)"
}

/**
 * What one run used and how it ended (spec 22.8.2 and 22.8.3; plan 8H, "Changes to the design" 1, 7 and 8), by the
 * pinned paths and revisions that the run holds, which the store maps to its items: the run's [course]; the instructions
 * files that were present ([files], only [GuidanceKind.INSTRUCTIONS]); the memory entries that were present ([entries]);
 * the skills that it loaded or started with `/` ([skills], each its `SKILL.md`); the apps in whose windows a step acted
 * ([actedApps], by package), which decide the route lines of a failed run; and the [routine] that it replayed, if any.
 * toString prints only kinds and counts.
 */
class RunUse(
    val course: RunCourse,
    val files: List<GuidanceReference>,
    val entries: List<EntryUse>,
    val skills: List<GuidanceReference>,
    val actedApps: Set<String>,
    val routine: RoutineUse?,
) {
    override fun toString(): String =
        "RunUse(course=$course, files=${files.size}, entries=${entries.size}, skills=${skills.size}, actedApps=${actedApps.size}, routine=$routine)"
}

/**
 * Where a run's use goes at its end (spec 22.8.2; plan 8H): the store of the command's context counts it, in one
 * transaction; [NoUses] in a context whose learning loop is off (spec 22.8.3).
 */
interface UseRecorder {
    suspend fun record(use: RunUse)
}

/** The recorder of a context that counts nothing: an evaluation session's without its switch, a round without customizations and tests. */
object NoUses : UseRecorder {
    override suspend fun record(use: RunUse) = Unit

    override fun toString(): String = "NoUses"
}
