package dev.kestrel.agent.loop

import dev.kestrel.agent.observe.ScreenText
import dev.kestrel.agent.tools.AgentCall

/**
 * `skill` (spec 22.6.2; plan 8C): it acts on nothing and needs no safety check. A load puts the owner's text into the
 * step's result line, which the history never shrinks, so a loaded text stays whole while its step is in the request; a
 * text counts as loaded while a step that holds it is in the request ([Conversation.holdsStep]), so a text that a local
 * model's budget left out can be loaded again. A run holds at most `GuidanceBudgets.loaded` tokens of loaded texts; a load
 * that would pass them is measured without entering the run's vault ([RunGuidance.loadTokens]). The first load of a file
 * is a data step with progress; a search's matches are the step's data, as a data tool's are. Plan 8F adds skills and
 * their files.
 */
internal class SkillSteps(private val run: TaskRun) {
    // A loaded file's step and the tokens of its loaded text.
    private class Load(val step: Int, val tokens: Int)

    // Each loaded file's newest load, by its path.
    private val loads = mutableMapOf<String, Load>()

    fun step(call: AgentCall.Skill): Done {
        val step = run.replies
        call.query?.let { return search(call, it, step) }
        val name = call.name ?: return failed(call, step, NO_NAME)
        if (call.file != null) return failed(call, step, NO_FILES)
        val file = run.guidance.named(name) ?: return failed(call, step, NO_SUCH_NAME)
        loads[file.path]?.takeIf { run.conversation.holdsStep(it.step) }?.let { return failed(call, step, "Already loaded at step ${it.step}.") }
        if (run.guidance.inContext(file, run.conversation::holdsStep)) return failed(call, step, IN_CONTEXT)
        val held = loads.values.filter { run.conversation.holdsStep(it.step) }.sumOf { it.tokens }
        val tokens = run.guidance.loadTokens(file)
        if (held + tokens > run.guidance.loadedBudget) return failed(call, step, FULL)
        val text = run.guidance.load(file)
        loads[file.path] = Load(step, tokens)
        val result = "loaded the owner's instructions ${ScreenText.quoteWhole(file.name)}."
        return Done(call.tool, Outcome.DataOk(1), result = result, extra = text, summary = StepResult.line(step, result), progress = true)
    }

    private fun search(call: AgentCall.Skill, query: String, step: Int): Done {
        val found = run.guidance.search(query) ?: return Done(call.tool, Outcome.DataEmpty, result = NOTHING_FOUND, summary = StepResult.line(step, NOTHING_FOUND))
        val count = found.text.lines().size - 1
        val result = "found $count instructions file${if (count == 1) "" else "s"} for the query."
        return Done(call.tool, Outcome.DataOk(count), result = result, data = found, summary = StepResult.line(step, result))
    }

    private fun failed(call: AgentCall.Skill, step: Int, reason: String) =
        Done(call.tool, Outcome.Failed(reason), result = reason, summary = StepResult.line(step, reason))

    override fun toString(): String = "SkillSteps(loads=${loads.size})"

    private companion object {
        const val NO_NAME = "Give skill a name or a query."
        const val NO_FILES = "An instructions file has no other files to load."
        const val NO_SUCH_NAME = "Kestrel has no instructions file with that name; use skill with a query to find one."
        const val IN_CONTEXT = "Already in the context."
        const val FULL = "This run has loaded as much as it can; work with what is loaded."
        const val NOTHING_FOUND = "found nothing for the query."
    }
}
