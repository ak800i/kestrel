package dev.kestrel.agent.loop

import dev.kestrel.agent.CallFault
import dev.kestrel.agent.goal.Checklist
import dev.kestrel.agent.goal.ChecklistCheck
import dev.kestrel.agent.goal.ChecklistRules
import dev.kestrel.agent.goal.ChecklistState
import dev.kestrel.agent.goal.ItemState
import dev.kestrel.agent.tools.AgentCall

/** A finish stages the same edits as an action, but commits them only after the independent checks. */
internal class ChecklistSteps(private val run: TaskRun) {
    private var state: ChecklistState? = null
    private var lastSaved: Int? = null
    val checklist: Checklist? get() = state?.checklist

    /** The ids of the checklist's done items. */
    fun doneIds(): Set<String> = checklist?.items.orEmpty().filter { it.state == ItemState.DONE }.mapTo(mutableSetOf()) { it.id }

    /**
     * The ids of the done items that step [step] did and that the checklist held before it, from its start or from an
     * earlier step: an item that the step itself added is no plan that the step carried out (spec 11.7).
     */
    fun doneBy(step: Int): Set<String> =
        checklist?.items.orEmpty().filter { it.state == ItemState.DONE && it.step == step && (state?.added?.get(it.id) ?: 0) < step }
            .mapTo(mutableSetOf()) { it.id }

    class RideCheck(val saved: ChecklistCheck.Saved?, val errors: List<String>, val fault: CallFault?)

    fun start(started: Checklist?) {
        state = started?.let(ChecklistState::atStart)
    }

    fun finishRefusal(ride: RideCheck?): String? {
        val open = (ride?.saved?.state?.checklist ?: checklist)?.open.orEmpty().map { it.id }
        return when (open.size) {
            0 -> null
            1 -> "the checklist has an open item ${open.single()}; mark it done, skipped or failed"
            else -> "the checklist has open items ${ChecklistRules.listed(open)}; mark them done, skipped or failed"
        }
    }

    suspend fun update(call: AgentCall.UpdateChecklist, steps: Set<Int>): Done {
        val check = checkRide(call, steps)
        val changed = check.saved != null && check.saved.state != state
        val counted = !changed || lastSaved == run.replies - 1
        if (changed) lastSaved = run.replies
        val line = keep(check, standalone = true)
        return Done(
            call.tool, result = line, summary = "Step ${run.replies}: $line", last = line.trimEnd('.'),
            counted = counted, repair = check.fault.takeUnless { changed },
        )
    }

    fun checkRide(call: AgentCall.UpdateChecklist, steps: Set<Int>, finishing: Boolean = false): RideCheck {
        val edits = call.items.map { it.copy(text = it.text?.let(run.vault::spoken), why = it.why?.let(run.vault::spoken)) }
        val check = ChecklistRules.check(edits, state, steps, run.replies, call.focus, finishing, call.rejected)
        val issues = when (check) {
            is ChecklistCheck.Saved -> check.issues
            is ChecklistCheck.Refused -> if (edits.isEmpty() && call.errors.isNotEmpty()) emptyList() else listOf(check) + check.others
        }
        val fault = call.errors.firstOrNull()?.fault ?: issues.firstOrNull()?.let { CallFault(it.rule, step = it.step) }
        return RideCheck(check as? ChecklistCheck.Saved, call.errors.map { it.reason } + issues.map { it.reason }, fault)
    }

    suspend fun keep(check: RideCheck, standalone: Boolean = false): String {
        val saved = check.saved
        val prefix = if (standalone) "checklist" else "Checklist"
        val line = when {
            saved == null -> if (standalone) "update_checklist failed:" else "Checklist not saved:"
            saved.state == state -> "$prefix unchanged."
            else -> {
                state = saved.state
                val items = saved.state.checklist
                run.trace.checklist(items)
                val ids = saved.sent.takeIf { it.isNotEmpty() }?.joinToString(", ", " (", ")").orEmpty()
                val assigned = saved.assigned.entries.joinToString(", ") { (entry, id) -> "entry $entry became $id" }
                    .takeIf { it.isNotEmpty() }?.let { " ${it.replaceFirstChar(Char::uppercase)}." }.orEmpty()
                "$prefix saved, ${items.done} of ${items.items.size} done$ids.$assigned"
            }
        }
        return (listOf(line) + check.errors).joinToString(" ")
    }

    fun notKept(ride: RideCheck): String =
        (listOf("Checklist not saved: the finish was not accepted.") + ride.errors).joinToString(" ")

    fun references(steps: Set<Int>): String {
        val open = checklist?.open.orEmpty()
        val ids = open.joinToString(", ") { it.id }.ifEmpty { "none" }
        val since = open.minOfOrNull { state?.added?.get(it.id) ?: 1 } ?: 1
        val eligible = steps.filter { it >= since }.sorted().takeLast(ChecklistRules.MAX_ITEMS).joinToString(", ").ifEmpty { "none" }
        return "Open: $ids. Eligible steps: $eligible."
    }
}
