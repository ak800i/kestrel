package dev.kestrel.eval.androidworld

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * One AndroidWorld task's line (plan 9B, decisions 3, 24 and 25), which `androidworld task` writes as one JSON object and
 * the adapter adds to the trial's `tasks.jsonl`: the attempt and its last phase, the run's termination (Kestrel's
 * `EndReason`), its final claim and its audit's outcome, kept apart, and [done], AndroidWorld's `done` by the one mapping
 * [doneOf]; the run line's kinds and counts; the questions that it asked and what blocked it, by kind; whether the
 * accessibility services had to be set again; the installed forwarder's hash; the effective limits; the provider error's
 * kind; where Kestrel's own failure was thrown when it ended the run ([failure], classes and frames only, as
 * `agent-task`'s `failure=` gives it); the run's answer; and a fault of the machinery. Never a prompt, a reply or a screen's text.
 */
@Serializable
data class TaskLine(
    val attempt: String,
    val phase: String,
    val termination: String? = null,
    val claim: String = CLAIM_NONE,
    val audit: String = AUDIT_NOT_RUN,
    val vision: String? = null,
    val formatting: String? = null,
    val done: Boolean = false,
    val steps: Int? = null,
    val workMs: Long? = null,
    val credits: Double? = null,
    val models: String? = null,
    val usage: String? = null,
    val switches: Int? = null,
    val mode: String? = null,
    val context: String? = null,
    val fronts: String? = null,
    val path: String? = null,
    val answerFrom: String? = null,
    val answer: String? = null,
    val asked: List<String> = emptyList(),
    val blocked: List<String> = emptyList(),
    val servicesRestored: Int = 0,
    val forwarderSha256: String? = null,
    val limits: String? = null,
    val error: String? = null,
    val failure: String? = null,
    val fault: String? = null,
) {
    init {
        require(done == doneOf(claim)) { "A task line's done is its claim's (decision 25)" }
    }

    companion object {
        const val CLAIM_COMPLETE = "complete"
        const val CLAIM_IMPOSSIBLE = "impossible"
        const val CLAIM_NONE = "none"
        const val AUDIT_NOT_RUN = "not-run"

        /** The attempt's phases (decision 24), in their order. */
        val PHASES = listOf("prepared", "delivering", "started", "ended", "evaluated")

        /**
         * AndroidWorld's `done` (decision 25): true exactly when the run made a final claim, a claim of completion or an
         * explicit report that the task is impossible; every run without one is as an agent that ran out of steps.
         */
        fun doneOf(claim: String): Boolean = when (claim) {
            CLAIM_COMPLETE, CLAIM_IMPOSSIBLE -> true
            CLAIM_NONE -> false
            else -> throw IllegalArgumentException("A claim is complete, impossible or none, not $claim")
        }

        private val JSON = Json { encodeDefaults = true; explicitNulls = true }

        /** The line as one JSON object, every field written, as --out and the console take it. */
        fun encode(line: TaskLine): String = JSON.encodeToString(serializer(), line)

        /** Whether [claim] with the evaluator's [score] is a false completion: only a claim of completion counts. */
        fun falseCompletion(claim: String, score: Double): Boolean = claim == CLAIM_COMPLETE && score < 1.0
    }
}
