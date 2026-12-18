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

    /** The run starts with [started], the checklist that a resumed goal brings, inside the run's own end and report. */
    fun start(started: Checklist?) {
        state = started?.let(ChecklistState::atStart)
    }

    /** Why `finish` may not end the run yet: the items that are still to do or being done; null when none is. */
    fun finishRefusal(): String? {
        val open = checklist?.open.orEmpty().map { it.id }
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
     * rules as update_checklist, except that the step's call stands between it and the last update, and saved before that
     * call runs. Its sentence goes into that call's result; a refused update leaves the checklist as it was, and the call
     * still runs.
     */
    suspend fun ride(call: AgentCall.UpdateChecklist, steps: Set<Int>): String = when (val check = check(call, steps)) {
        is ChecklistCheck.Refused -> "Checklist not saved: ${check.reason.trimEnd('.')}."
        is ChecklistCheck.Saved -> "${save(check).replaceFirstChar(Char::uppercase)}."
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
    }
}
