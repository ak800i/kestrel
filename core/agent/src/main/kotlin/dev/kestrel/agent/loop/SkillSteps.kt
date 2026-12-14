package dev.kestrel.agent.loop

import dev.kestrel.agent.guidance.PinnedSkill
import dev.kestrel.agent.observe.ScreenText
import dev.kestrel.agent.tools.AgentCall

/**
 * `skill` (spec 22.6.2; plans 8C and 8F): it acts on nothing and needs no safety check. It loads an instructions file or
 * a skill by its name, or a file that a skill's `SKILL.md` links to by the skill's name and the file, and searches the
 * index's texts. A load puts the owner's text into the step's result line, which the history never shrinks, so a loaded
 * text stays whole while its step is in the request; a text counts as loaded while a step that holds it is in the request
 * ([Conversation.holdsStep]), so a text that a compaction left out with its step (D54) can be loaded again. A run holds
 * at most `GuidanceBudgets.loaded` tokens of loaded texts, the skill that the owner started with its `/` among them
 * ([RunGuidance.startedTokens]); a load that would pass them is measured without entering the run's vault and refused, so
 * that no earlier message changes. The first load of a text in a run is a data step with progress, and the goal's record
 * learns its name once ([RunTrace.loaded]); a refused load is neither. A search's matches are the step's data, as a data
 * tool's are.
 */
internal class SkillSteps(private val run: TaskRun) {
    // A loaded text's step and the tokens of its loaded text.
    private class Load(val step: Int, val tokens: Int)

    // Each loaded text's newest load, by its path in the store.
    private val loads = mutableMapOf<String, Load>()

    suspend fun step(call: AgentCall.Skill): Done = when (call) {
        is AgentCall.Skill.Search -> search(call, run.replies)
        is AgentCall.Skill.Load -> load(call, run.replies)
    }

    private suspend fun load(call: AgentCall.Skill.Load, step: Int): Done {
        val named = run.guidance.named(call.name) ?: return failed(call, step, NO_SUCH_NAME)
        if (named is RunGuidance.Named.Skill && !run.guidance.mayLoad(named.skill)) return failed(call, step, OWNER_STARTS)
        val file = call.file ?: return loadNamed(call, step, named)
        val skill = (named as? RunGuidance.Named.Skill)?.skill ?: return failed(call, step, NO_FILES)
        return loadFile(call, step, skill, file)
    }

    private suspend fun loadNamed(call: AgentCall.Skill.Load, step: Int, named: RunGuidance.Named): Done {
        held(named.path)?.let { return failed(call, step, alreadyLoaded(it)) }
        if (run.guidance.inContext(named, run.conversation::holdsStep)) return failed(call, step, IN_CONTEXT)
        val tokens = run.guidance.loadTokens(named)
        if (!fits(tokens)) return failed(call, step, FULL)
        val loaded = run.guidance.load(named)
        val result = when (named) {
            is RunGuidance.Named.Instructions -> "loaded the owner's instructions ${ScreenText.quoteWhole(loaded.name)}."
            is RunGuidance.Named.Skill -> "loaded the owner's skill ${ScreenText.quoteWhole(loaded.name)}."
        }
        return loadedDone(call, step, named.path, named.name, tokens, loaded, result)
    }

    private suspend fun loadFile(call: AgentCall.Skill.Load, step: Int, skill: PinnedSkill, file: String): Done {
        val link = skill.links.firstOrNull { it.file == file } ?: return failed(call, step, NOT_LINKED)
        held(link.path)?.let { return failed(call, step, alreadyLoaded(it)) }
        val text = run.advisory("guidance", null) { run.ports.guidance.skillFile(link) } ?: return failed(call, step, UNREADABLE)
        val tokens = run.guidance.fileTokens(link, text)
        if (!fits(tokens)) return failed(call, step, FULL)
        val loaded = run.guidance.loadFile(skill, link, text)
        val result = "loaded the file ${ScreenText.quoteWhole(loaded.file!!)} of the owner's skill ${ScreenText.quoteWhole(loaded.name)}."
        return loadedDone(call, step, link.path, skill.name, tokens, loaded, result)
    }

    // The step that held the newest load of the text at [path], while that step is in the request.
    private fun held(path: String): Int? = loads[path]?.step?.takeIf(run.conversation::holdsStep)

    // Whether [tokens] more fit the run's budget of loaded texts beside the loads that the request holds.
    private fun fits(tokens: Int): Boolean =
        run.guidance.startedTokens + loads.values.filter { run.conversation.holdsStep(it.step) }.sumOf { it.tokens } + tokens <= run.guidance.loadedBudget

    // A load that worked: the text below the result line, a data step with progress the first time in the run, and the
    // name of the skill or instructions file ([name]) for the goal's record.
    private suspend fun loadedDone(call: AgentCall.Skill.Load, step: Int, path: String, name: String, tokens: Int, loaded: RunGuidance.Loaded, result: String): Done {
        val first = path !in loads
        loads[path] = Load(step, tokens)
        run.trace.loaded(name)
        return Done(call.tool, Outcome.DataOk(1), result = result, extra = loaded.text, summary = StepResult.line(step, result), progress = first)
    }

    private fun search(call: AgentCall.Skill.Search, step: Int): Done {
        val found = run.guidance.search(call.query) ?: return Done(call.tool, Outcome.DataEmpty, result = NOTHING_FOUND, summary = StepResult.line(step, NOTHING_FOUND))
        val count = found.count
        val result = "found $count match${if (count == 1) "" else "es"} for the query."
        return Done(call.tool, Outcome.DataOk(count), result = result, data = found.text, summary = StepResult.line(step, result))
    }

    private fun failed(call: AgentCall.Skill, step: Int, reason: String) =
        Done(call.tool, Outcome.Failed(reason), result = reason, summary = StepResult.line(step, reason))

    private fun alreadyLoaded(step: Int) = "Already loaded at step $step."

    override fun toString(): String = "SkillSteps(loads=${loads.size})"

    private companion object {
        const val NO_FILES = "An instructions file has no other files to load."
        const val NO_SUCH_NAME = "Kestrel has no skill or instructions file with that name; use skill with a query to find one."
        const val NOT_LINKED = "Kestrel loads only the files that the skill's SKILL.md links to."
        const val OWNER_STARTS = "The owner starts this skill himself."
        const val UNREADABLE = "Kestrel could not read that file; work without it."
        const val IN_CONTEXT = "Already in the context."
        const val FULL = "This run has loaded as much as it can; work with what is loaded."
        const val NOTHING_FOUND = "found nothing for the query."
    }
}
