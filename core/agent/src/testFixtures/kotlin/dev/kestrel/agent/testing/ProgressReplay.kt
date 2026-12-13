package dev.kestrel.agent.testing

import dev.kestrel.agent.loop.Outcome
import dev.kestrel.agent.loop.Progress
import dev.kestrel.agent.observe.Observation

/** What a replayed step's action brought, as a run's result line names it. */
enum class ReplayKind {
    ANOTHER_SCREEN,
    TARGET_CHANGED,
    CHANGED_ELSEWHERE,
    NOTHING_CHANGED,
    SLIDER_MOVED,
    SLIDER_STAYED,
    DATA,
    ANSWERED,
    NO_ANSWER,
    ADDED,
    OWNER_DID_IT,
    FAILED,
}

/**
 * One recorded step of a run (plan 9A, Task 7, behaviour 10): its [tool]'s name, what its action brought ([kind]), the
 * observation after it, if it brought one, a data tool's result text, and the target and the screen that it acted on, which
 * today's rule needs. It holds the owner's data, so it prints only its tool and its kind.
 */
data class ReplayStep(
    val tool: String,
    val kind: ReplayKind,
    val observation: String? = null,
    val data: String? = null,
    val target: String? = null,
    val screen: String? = null,
) {
    override fun toString(): String = "ReplayStep(tool=$tool, kind=$kind)"
}

/**
 * What the replay says of one step: whether its observation's fingerprint was new to the run ([newFingerprint]), whether
 * the rule before plan 9A took it for progress ([progressToday]) and whether [Progress] does ([progressNew]), whether its
 * action moved its target ([targetMoved]), and how many steps in a row made no progress after it by [Progress]. Booleans
 * and counts only.
 */
data class ReplayVerdict(
    val newFingerprint: Boolean,
    val progressToday: Boolean,
    val progressNew: Boolean,
    val targetMoved: Boolean,
    val withoutProgressInARow: Int,
)

/**
 * The controller's replay of a device's recorded steps (plan 9A, Task 7, behaviour 10): it runs the loop's own [Progress]
 * over them, beside the rule before plan 9A, so that the device's evidence shows where the two differ without a model.
 * The replay never resets the count at a switch of models: it shows the steps without progress in a row as the
 * recording has them, and the step at which the count reaches [dev.kestrel.agent.loop.Escalation.STUCK_STEPS] is the one
 * after which the run switched.
 */
object ProgressReplay {
    /** The verdicts of [steps], after the observations [before] them, the first of which is the run's first observation. */
    fun replay(before: List<String>, steps: List<ReplayStep>): List<ReplayVerdict> {
        require(before.isNotEmpty()) { "A replay starts from the run's first observation." }
        val fingerprints = before.map(Observation::fingerprintOf)
        val progress = Progress(fingerprints.first())
        fingerprints.drop(1).forEach(progress::saw)
        val seen = fingerprints.toMutableSet()
        val today = TodaysRule()
        return steps.map { step ->
            val fingerprint = step.observation?.let(Observation::fingerprintOf)
            ReplayVerdict(
                newFingerprint = fingerprint != null && seen.add(fingerprint),
                progressToday = today.record(step),
                progressNew = progress.record(
                    step.tool,
                    step.kind.outcome,
                    fingerprint,
                    step.data,
                    added = step.kind == ReplayKind.ADDED,
                    ownerDidIt = step.kind == ReplayKind.OWNER_DID_IT,
                ),
                targetMoved = step.kind == ReplayKind.TARGET_CHANGED,
                withoutProgressInARow = progress.withoutProgress,
            )
        }
    }

    // The outcome that a step of [kind] had in the loop; `look_closer`'s added elements and the owner's hand-over have none.
    private val ReplayKind.outcome: Outcome?
        get() = when (this) {
            ReplayKind.ANOTHER_SCREEN -> Outcome.AnotherScreen(null)
            ReplayKind.TARGET_CHANGED -> Outcome.TargetChanged
            ReplayKind.CHANGED_ELSEWHERE -> Outcome.ChangedElsewhere
            ReplayKind.NOTHING_CHANGED -> Outcome.NothingChanged
            ReplayKind.SLIDER_MOVED -> Outcome.SliderAt(null, moved = true)
            ReplayKind.SLIDER_STAYED -> Outcome.SliderAt(null, moved = false)
            ReplayKind.DATA -> Outcome.DataOk(1)
            ReplayKind.ANSWERED -> Outcome.Answered
            ReplayKind.NO_ANSWER -> Outcome.NoAnswer
            ReplayKind.FAILED -> Outcome.Failed("replayed")
            ReplayKind.ADDED, ReplayKind.OWNER_DID_IT -> null
        }

    // Spec 11.7's progress before plan 9A, which the replay compares with: another screen and a moved target were always
    // progress, a change elsewhere once per tool, target and screen, a data tool's result when it differed from the tool's
    // earlier ones, and a slider that moved.
    private class TodaysRule {
        private val elsewhere = mutableSetOf<Triple<String, String?, String?>>()
        private val results = mutableMapOf<String, MutableSet<String>>()

        fun record(step: ReplayStep): Boolean = when (step.kind) {
            ReplayKind.ANOTHER_SCREEN, ReplayKind.TARGET_CHANGED, ReplayKind.ANSWERED, ReplayKind.ADDED, ReplayKind.OWNER_DID_IT,
            ReplayKind.SLIDER_MOVED,
            -> true
            ReplayKind.CHANGED_ELSEWHERE -> elsewhere.add(Triple(step.tool, step.target, step.screen))
            ReplayKind.DATA -> step.data != null && results.getOrPut(step.tool) { mutableSetOf() }.add(step.data)
            ReplayKind.NOTHING_CHANGED, ReplayKind.SLIDER_STAYED, ReplayKind.NO_ANSWER, ReplayKind.FAILED -> false
        }
    }
}
