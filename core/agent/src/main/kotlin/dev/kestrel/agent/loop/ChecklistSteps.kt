package dev.kestrel.agent.loop

import dev.kestrel.agent.CallFault
import dev.kestrel.agent.CallRule
import dev.kestrel.agent.goal.Checklist
import dev.kestrel.agent.goal.ChecklistCheck
import dev.kestrel.agent.goal.ChecklistRules
import dev.kestrel.agent.goal.ChecklistState
import dev.kestrel.agent.tools.AgentCall
import dev.kestrel.agent.tools.Tools

/**
 * The run's checklist (design 7.2 of sub-project 7): it starts as the checklist that a resumed goal brings, and each call
 * of `update_checklist` that `ChecklistRules` accepts changes it and is reported to the goal. A call that breaks a rule,
 * and a call right after a saved one with no other tool between them, is an invalid tool call. Its texts are kept in their
 * spoken form, each placeholder as its kind's words, as `say` speaks them. While an item is open, `finish` may not end
 * the run.
 */
internal class ChecklistSteps(private val run: TaskRun) {
    // With the checklist, the next new id and the step at which the run added each item; null before the first checklist.
    private var state: ChecklistState? = null

    val checklist: Checklist? get() = state?.checklist

    // Whether the newest step saved the checklist.
    private var savedLast = false

    /** A ride's check before it is saved: the sentence of its refusal, or the checklist that it would save. */
    sealed interface RideCheck {
        data class Refused(val sentence: String) : RideCheck

        data class Accepted(val saved: ChecklistCheck.Saved) : RideCheck
    }

    /** The run starts with [started], the checklist that a resumed goal brings, inside the run's own end and report. */
    fun start(started: Checklist?) {
        state = started?.let(ChecklistState::atStart)
    }

    /**
     * Why `finish` may not end the run yet: the items that are still to do or being done, in [closing], the checklist that
     * the finish's ride would save, or else in the run's checklist; null when none is.
     */
    fun finishRefusal(closing: Checklist? = null): String? {
        val open = (closing ?: checklist)?.open.orEmpty().map { it.id }
        return when (open.size) {
            0 -> null
            1 -> "the checklist has an open item ${open.single()}; mark it done, skipped or failed"
            else -> "the checklist has open items ${ChecklistRules.listed(open)}; mark them done, skipped or failed"
        }
    }

    /** A step of [tool] ran or was refused; any tool but update_checklist ends a row of updates. */
    fun stepped(tool: String) {
        if (tool != Tools.UPDATE_CHECKLIST) savedLast = false
    }

    /** Checks [call], the run's current step, against the rules, with [steps] the steps of this run that an item may be done by. */
    suspend fun update(call: AgentCall.UpdateChecklist, steps: Set<Int>): Done {
        if (savedLast) return refused(call, TWICE, CallFault(CallRule.CHECKLIST_RIGHT_AFTER))
        return when (val check = check(call, steps)) {
            is ChecklistCheck.Refused -> refused(call, check.reason, CallFault(check.rule, step = check.step))
            is ChecklistCheck.Saved -> {
                savedLast = true
                val saved = save(check)
                Done(call.tool, result = "$saved.", summary = "Step ${run.replies}: $saved.", last = saved, counted = false)
            }
        }
    }

    /**
     * The checklist's update [call] that rides along with the step's own call ([Tools.RIDE]; spec 11.4): checked by the same
     * rules as update_checklist, except that the step's call stands between it and the last update, and saved after that
     * call ran, with [steps] holding the call's own step when it acted without failing or gave a result (plan 9B's fix
     * round 4). Its sentence goes into that call's result; a refused update leaves the checklist as it was.
     */
    suspend fun ride(call: AgentCall.UpdateChecklist, steps: Set<Int>): String = when (val check = checkRide(call, steps)) {
        is RideCheck.Refused -> check.sentence
        is RideCheck.Accepted -> keep(check)
    }

    /**
     * [call]'s check without saving it: `finish` checks its ride before its own checks, with the finish's own step among
     * [steps], because the finish gives the answer that an item may be done by, and keeps it ([keep]) only when it is
     * accepted (plan 9B's fix round 4).
     */
    fun checkRide(call: AgentCall.UpdateChecklist, steps: Set<Int>): RideCheck = when (val check = check(call, steps)) {
        is ChecklistCheck.Refused -> RideCheck.Refused("Checklist not saved: ${check.reason.trimEnd('.')}.")
        is ChecklistCheck.Saved -> RideCheck.Accepted(check)
    }

    /** Saves the ride that [checkRide] accepted, and says so. */
    suspend fun keep(ride: RideCheck.Accepted): String = "${save(ride.saved).replaceFirstChar(Char::uppercase)}."

    /** The sentence of a finish's ride when the finish did not end the run: its refusal, or that it was not saved. */
    fun notKept(ride: RideCheck): String = when (ride) {
        is RideCheck.Refused -> ride.sentence
        is RideCheck.Accepted -> FINISH_NOT_ACCEPTED
    }

    private fun check(call: AgentCall.UpdateChecklist, steps: Set<Int>): ChecklistCheck {
        val drafts = call.items.map { it.copy(text = run.vault.spoken(it.text), why = it.why?.let(run.vault::spoken)) }
        return ChecklistRules.check(drafts, state, steps, run.replies)
    }

    // Saves the checklist that [check] accepted, reports it to the goal, and says so.
    private suspend fun save(check: ChecklistCheck.Saved): String {
        state = check.state
        val checklist = check.state.checklist
        run.trace.checklist(checklist)
        return "checklist saved, ${checklist.done} of ${checklist.items.size} done (${check.sent.joinToString(", ")})"
    }

    private fun refused(call: AgentCall.UpdateChecklist, reason: String, fault: CallFault): Done {
        val what = "update_checklist failed: ${reason.trimEnd('.')}"
        return Done(call.tool, result = "$what.", summary = "Step ${run.replies}: $what.", last = what, fault = fault)
    }

    override fun toString(): String = "ChecklistSteps(checklist=$checklist, savedLast=$savedLast)"

    private companion object {
        const val TWICE = "it came right after the last update; act on the screen or with another tool before you update the checklist again"
        const val FINISH_NOT_ACCEPTED = "Checklist not saved: the finish was not accepted."
    }
}
