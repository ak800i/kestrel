package dev.kestrel.agent.loop

import dev.kestrel.agent.ModelSwitch
import dev.kestrel.agent.StepNote
import dev.kestrel.agent.SwitchTrigger
import dev.kestrel.agent.goal.CreditLimit
import dev.kestrel.agent.goal.GoalLimits
import dev.kestrel.agent.port.AgentClock
import dev.kestrel.agent.port.ModelInfo
import dev.kestrel.agent.port.RoleModel
import dev.kestrel.agent.transcript.RunChoice
import dev.kestrel.providers.http.ProviderError
import dev.kestrel.providers.profiles.ModelRole

/** The limit that a round reached (design 7.4 of sub-project 7). */
enum class Limit { REPLIES, TIME, CREDITS }

/**
 * One round's limits (design 7.4, D7 and D22 of sub-project 7): at most [GoalLimits.replies] model replies, invalid ones
 * included; at most [GoalLimits.workMinutes] of Kestrel's own working time, where the time spent waiting for the owner and
 * a paused task do not count; and for a profile whose spending counts credits, at most [GoalLimits.credits] AI Credits,
 * which [spent] reads from the run's one record of each model's usage (plan 8I's fix round), so that the credits are kept
 * once; a round whose credits are [CreditLimit.None] never reaches a credit limit (plan 9B, decision 23). At the first
 * limit that a round reaches the loop asks "Continue?", and [nextRound] then allows the same again, counted from the
 * current totals.
 */
class Limits(private val clock: AgentClock, private val countsCredits: Boolean, private val round: GoalLimits, private val spent: () -> Double) {
    private val started = clock.elapsedMillis()
    private var waited = 0L
    private var replyLimit = round.replies
    private var workLimit = round.workMinutes * MINUTE_MILLIS
    private var creditLimit: Double? = round.credits.allowed()

    /** The run's AI Credits so far, over every model that answered it. */
    val credits: Double get() = spent()

    val workMillis: Long get() = clock.elapsedMillis() - started - waited

    /** Runs [block], a wait for the owner or a pause, whose time does not count as work. */
    suspend fun <T> waiting(block: suspend () -> T): T {
        val start = clock.elapsedMillis()
        try {
            return block()
        } finally {
            waited += clock.elapsedMillis() - start
        }
    }

    /** The first limit that the round has reached after [replies] model replies, or null. */
    fun reached(replies: Int): Limit? = when {
        replies >= replyLimit -> Limit.REPLIES
        workMillis >= workLimit -> Limit.TIME
        countsCredits && creditLimit?.let { credits >= it } == true -> Limit.CREDITS
        else -> null
    }

    /** How many replies the round still allows after [replies]. */
    fun left(replies: Int): Int = (replyLimit - replies).coerceAtLeast(0)

    /** The owner said yes to "Continue?": another round of the same size, from the current totals (D22). */
    fun nextRound(replies: Int) {
        replyLimit = replies + round.replies
        workLimit = workMillis + round.workMinutes * MINUTE_MILLIS
        creditLimit = round.credits.allowed()?.let { credits + it }
    }

    override fun toString(): String = "Limits(workMillis=$workMillis, credits=$credits, round=$round)"

    // The credits that one round of this limit allows, or null for no limit.
    private fun CreditLimit.allowed(): Double? = when (this) {
        is CreditLimit.Credits -> credits.toDouble()
        CreditLimit.None -> null
    }

    companion object {
        const val MINUTE_MILLIS = 60_000L
        const val STUCK_QUESTION = "I'm not getting anywhere. Should I keep trying?"
    }
}

/** What the escalation rules ask the loop to do after a step (design D7). */
enum class Escalate { NOTHING, SWITCHED, ASK_STUCK, END_INVALID, END_STUCK }

/**
 * Spec 11.7's escalation (design D7): every task starts with the lightweight model; after 3 steps in a row without
 * progress or 2 invalid tool calls on it, the task switches to the versatile model and both counts start again. On the
 * last model that the task can reach, 3 steps without progress ask the owner whether to keep trying, and 3 invalid tool
 * calls end the task. The last model is the versatile one, or, for a pinned model (spec 22.2.6; plan 8B), the pinned
 * model from the first step: it keeps the lightweight role, whose model its profile's two roles share, and never
 * switches. When both roles name the same model, the switch only resets the counts; when the profile check refused the
 * versatile model ([RoleModel.unusable]), the task does not switch and ends as stuck instead (D32 item 36).
 */
class Escalation(private val model: ModelInfo) {
    var role: ModelRole = ModelRole.LIGHTWEIGHT
        private set

    /** How many times the task switched to the versatile model, which the task's report counts (plan 9A, Task 4). */
    var transition: ModelSwitch? = null
        private set
    private val invalid = mutableListOf<String>()

    val current: RoleModel get() = if (role == ModelRole.LIGHTWEIGHT) model.lightweight else model.versatile

    // Whether the task runs on the last model that it can reach.
    private val onLastModel: Boolean get() = model.choice == RunChoice.PINNED || role == ModelRole.VERSATILE

    /** After an invalid tool call (D4), which [progress] does not count. */
    fun invalid(progress: Progress, tool: String? = null, afterStep: Int = 0): Escalate {
        invalid += tool ?: StepNote.NO_TOOL
        return when {
            onLastModel -> if (invalid.size >= VERSATILE_INVALID) Escalate.END_INVALID else Escalate.NOTHING
            invalid.size >= LIGHT_INVALID -> switch(progress, ModelSwitch(SwitchTrigger.INVALID_CALLS, invalid.toList(), afterStep))
            else -> Escalate.NOTHING
        }
    }

    /** After a step that [progress] has counted. */
    fun afterStep(progress: Progress, afterStep: Int = 0): Escalate = when {
        progress.withoutProgress < STUCK_STEPS -> Escalate.NOTHING
        onLastModel -> Escalate.ASK_STUCK
        else -> switch(progress, ModelSwitch(SwitchTrigger.NO_PROGRESS, progress.stalledTools(), afterStep))
    }

    /**
     * Whether [error] on the lightweight model moves the task to the versatile model, which repeats the step (spec 14.2:
     * "two retries with backoff, then a switch"); `ProfileClient` has already retried. A pinned model never moves.
     */
    fun switchesFor(error: ProviderError, progress: Progress, afterStep: Int = 0): Boolean {
        val passing = error == ProviderError.Timeout || error is ProviderError.RateLimited || error is ProviderError.ServerError
        return passing && !onLastModel && model.versatile.unusable == null &&
            model.versatile.id != model.lightweight.id && switch(progress, ModelSwitch(SwitchTrigger.PROVIDER_ERROR, emptyList(), afterStep)) == Escalate.SWITCHED
    }

    /** The owner said yes to "Should I keep trying?". */
    fun keepTrying(progress: Progress) {
        progress.reset()
    }

    private fun switch(progress: Progress, cause: ModelSwitch): Escalate {
        progress.reset()
        invalid.clear()
        if (model.versatile.unusable != null) return Escalate.END_STUCK
        role = ModelRole.VERSATILE
        transition = cause
        return Escalate.SWITCHED
    }

    override fun toString(): String = "Escalation(role=$role, invalid=${invalid.size}, switch=${transition?.trigger})"

    companion object {
        const val STUCK_STEPS = 3

        /** Kestrel's own message after the last step at a switch for steps without progress (spec 11.7; plan 9A, Task 7). */
        const val STUCK_SWITCH_NOTE =
            "Kestrel: the last $STUCK_STEPS steps brought nothing new, so a more capable model goes on. Use what the earlier steps read, " +
                "or a data tool, before you open a screen again."
        const val LIGHT_INVALID = 2
        const val VERSATILE_INVALID = 3
    }
}
