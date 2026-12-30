package dev.kestrel.agent.loop

import dev.kestrel.agent.CallFault
import dev.kestrel.agent.StepFailure
import dev.kestrel.agent.StepNote
import dev.kestrel.agent.StepVerdict
import dev.kestrel.safety.Decision
import dev.kestrel.safety.FieldKind
import dev.kestrel.safety.TypedSource

/**
 * The run's steps as the evaluation's record names them (design D28 of sub-project 5; spec 16.5): one note for each reply
 * of the model, in their order, so that the path has as many steps as the report. A reply that ran nothing is noted at
 * once. A step that acts is noted when it starts, so that a step that ends the run, such as a declined question, a block of
 * test mode or `fail`, keeps its note; the safety check's last answer for the step's own action and a rule that the step
 * broke are added while it runs. A routine's replayed steps are no replies of the model and get no note.
 */
internal class StepPath {
    private val steps = mutableListOf<StepNote>()

    // Whether the newest note is the step that runs now.
    private var open = false

    val notes: List<StepNote> get() = steps.toList()

    /** A reply that broke [fault] and ran nothing; [tool] is its call's tool when Kestrel has that tool, [front] the app in front. */
    fun invalid(tool: String?, fault: CallFault, front: String?) {
        steps += StepNote(tool, fault = fault, front = front)
        open = false
    }

    /**
     * A step of [tool] starts; [typed] is where the text that it types came from, [field] the field that it types into, and
     * [front] the app in front of the screen that the model saw for it; [cited] are the numbers of the run's steps that a
     * `finish` names as its evidence.
     */
    fun started(tool: String, typed: TypedSource?, field: FieldKind?, front: String?, cited: List<Int> = emptyList()) {
        steps += StepNote(tool, typed, field, front = front, cited = cited.mapNotNull { steps.getOrNull(it - 1)?.tool })
        open = true
    }

    /** The safety check's [decision] for the running step's own action; the last one counts. */
    fun decided(decision: Decision) = change {
        it.copy(
            verdict = when (decision) {
                Decision.Run -> null
                is Decision.Confirm -> StepVerdict.CONFIRM
                is Decision.HandOver -> StepVerdict.HAND_OVER
                is Decision.Block -> StepVerdict.BLOCK
            },
        )
    }

    /** The running step's action had [outcome], which names how it failed when it failed, and the rule of a refusal. */
    fun acted(outcome: Outcome?) = change {
        val refused = outcome as? Outcome.Refused
        it.copy(failure = StepFailure.of(outcome), refusedBy = refused?.rule, refusedApp = refused?.app, cause = (outcome as? Outcome.Failed)?.cause ?: (outcome as? Outcome.DataOk)?.cause)
    }

    /** The running step's call broke [fault] after all, as a refused `update_checklist` or `finish`. */
    fun broke(fault: CallFault) = change { it.copy(fault = fault) }

    /** The running step waited [seconds] for a time of the owner's or for a notification. */
    fun waited(seconds: Long) = change { it.copy(waitedSeconds = seconds) }

    /** The running step ended. */
    fun ended() {
        open = false
    }

    private fun change(update: (StepNote) -> StepNote) {
        if (open) steps[steps.lastIndex] = update(steps.last())
    }

    override fun toString(): String = "StepPath(steps=${steps.size}, open=$open)"
}
