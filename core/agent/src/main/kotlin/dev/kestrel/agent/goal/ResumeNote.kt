package dev.kestrel.agent.goal

import dev.kestrel.agent.port.WaitFor

/** Why a goal resumes in a new run (design 7.6 of sub-project 7), in the words of its task message. */
enum class ResumeCause(val words: String) {
    LIMIT("a pause at a limit"),
    INTERRUPTION("an interruption"),
    RESTART("a restart of Kestrel"),
}

/** A wait that ended with its goal's run (spec 11.7): when it was to end at the latest, on the wall clock, and what it was [for][waitsFor]. */
data class OpenWait(val endsAtWall: Long, val waitsFor: WaitFor = WaitFor.TIME)

/**
 * Set when a goal resumes in a new run (design 7.6 of sub-project 7): why, what Kestrel did so far, its ledger lines in
 * Kestrel's own words, which the run's task message names, so that no earlier step is done again, and the owner's
 * steering that the goal's earlier rounds took ([steered], oldest first, in its record's form), which the message names as
 * his instructions (plan 7A at plan 7B's request). Steering that still waits in the goal's inbox reaches the run through
 * `GoalPort.takeSteering()` and is not in [steered]. [loaded] names the skills and instructions files that the goal's
 * earlier runs loaded with `skill` (spec 22.6.2; plan 8F), in their record's form, which the run's task message names, so
 * that the model can load them again. [wait] is the wait that the goal was in (spec 11.7).
 * toString prints only counts.
 */
data class ResumeNote(
    val after: ResumeCause,
    val done: List<String>,
    val steered: List<Steer> = emptyList(),
    val loaded: List<String> = emptyList(),
    val wait: OpenWait? = null,
) {
    override fun toString(): String = "ResumeNote(after=$after, done=${done.size}, steered=${steered.size}, loaded=${loaded.size}, wait=$wait)"
}
