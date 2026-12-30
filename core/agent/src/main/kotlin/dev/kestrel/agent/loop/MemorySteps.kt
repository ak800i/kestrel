package dev.kestrel.agent.loop

import dev.kestrel.agent.guidance.GuidanceBudgets
import dev.kestrel.agent.guidance.GuidanceText
import dev.kestrel.agent.guidance.MemoryAuthor
import dev.kestrel.agent.guidance.MemoryChange
import dev.kestrel.agent.guidance.MemoryDialogue
import dev.kestrel.agent.guidance.MemoryOutcome
import dev.kestrel.agent.guidance.MemoryRecall
import dev.kestrel.agent.guidance.MemorySource
import dev.kestrel.agent.guidance.MemoryTexts
import dev.kestrel.agent.guidance.MemoryWrite
import dev.kestrel.agent.port.AnswerKind
import dev.kestrel.agent.tools.AgentCall
import dev.kestrel.safety.Category
import dev.kestrel.safety.Redactor

/**
 * The `memory` tool (spec 22.5.5; D44; plan 8E). `recall` reads the command's pinned memory with its own changes on top
 * ([TaskRun.memory]; spec 22.5.2), private entries included, and gives only its matches, as the owner's text under Kestrel's header, within the search's budget,
 * redacted once as they enter. `add`, `change` and `remove` go through the context's [dev.kestrel.agent.guidance.MemoryWrites]:
 * Kestrel's code checks the change first, and a change that it refuses asks the owner nothing; otherwise the owner is asked
 * ([AnswerKind.MEMORY]: yes or no by voice; Yes, No and "Edit…" on the text channel, whose typed entry is checked and asked
 * about again, at most [MemoryDialogue.MAX_EDITS] times, the last round without "Edit…" ([AnswerKind.MEMORY_FINAL]):
 * [MemoryDialogue], which Kestrel's own requests share), and only his yes writes, as Kestrel's own revision of what the
 * question showed. A store that fails to check or to write is logged and is no write ([MemoryTexts.FAILED]). The result
 * says what happened, in [MemoryTexts]' words. Each `add` and `change` carries who asked for it ([MemorySource]; plan 8H).
 */
internal class MemorySteps(private val run: TaskRun) {
    suspend fun step(call: AgentCall.Memory): Done = when (call) {
        is AgentCall.Memory.Recall -> recall(call)
        is AgentCall.Memory.Add -> change(call, MemoryChange.Add(call.entry, call.file, source()))
        is AgentCall.Memory.Change -> change(call, MemoryChange.Change(call.entry, call.replacement, source()))
        is AgentCall.Memory.Remove -> change(call, MemoryChange.Remove(call.entry))
    }

    // Plan 8H, decision 21: the owner asked for the write when his command's words, or his steering so far, ask to remember
    // or forget (the run's allowance at this step); an answer to the model's question never does, nor the model's arguments.
    private fun source(): MemorySource =
        if (run.safety.allowance.allows(Category.REMEMBERING)) MemorySource.OWNER_ASKED else MemorySource.MODEL_PROPOSED

    private fun recall(call: AgentCall.Memory.Recall): Done {
        val matches = MemoryRecall.matches(run.memory.files, call.query)
        val budget = GuidanceBudgets.of(run.ports.model.model).search
        // The most matches whose text fits the budget, measured with a copy of the run's vault, so that what is left out
        // never puts its secrets into the vault.
        val shown = (matches.size downTo 1).firstOrNull { n ->
            GuidanceText.tokens(Redacted.of(Redactor(run.redactor.vault.copy()), MemoryRecall.text(matches, n)).text) <= budget
        } ?: 0
        if (shown == 0) return done(call, MemoryRecall.NONE, progress = false, last = "memory recall → none")
        val text = Redacted.of(run.redactor, MemoryRecall.text(matches, shown))
        // Plan 8H: the entries that the result shows are present from the request after this step.
        run.memory.recalled(matches.take(shown))
        run.auditNote(call.tool, text.text)
        return Done(
            call.tool,
            result = "found $shown ${if (shown == 1) "entry" else "entries"} of the owner's memory.",
            summary = "Step ${run.replies}: memory recall → $shown.",
            last = "memory recall → $shown",
            progress = true,
            extra = text,
            proves = true,
        )
    }

    // Spec 22.5.5: the one dialogue of a memory change. Only the store's calls are advice, whose failure is logged and is no
    // write; the owner's question goes through his channel like every other question, and its failure is the run's.
    private suspend fun change(call: AgentCall.Memory, change: MemoryChange): Done {
        val writes = run.ports.guidance.writes
        val outcome = MemoryDialogue.ask(
            change,
            check = { run.recalled(null) { writes.check(it) } },
            apply = { ready -> run.changing(MemoryTexts.did(ready), { it is MemoryWrite.Done }) { run.recalled(null) { writes.apply(ready, MemoryAuthor.KESTREL) } } },
        ) { question, editable -> run.talk.ask(run.spokenWhole(question), AnswerKind.memory(editable)) }
        return when (outcome) {
            is MemoryOutcome.Written -> written(call, outcome)
            MemoryOutcome.Declined -> done(call, MemoryTexts.DECLINED, progress = false)
            MemoryOutcome.Changed -> done(call, MemoryTexts.CHANGED, progress = false)
            is MemoryOutcome.Refused -> done(call, MemoryTexts.refused(outcome.reason), progress = false)
            MemoryOutcome.Failed -> done(call, MemoryTexts.FAILED, progress = false)
        }
    }

    // The command reads its own change from here on (spec 22.5.2), and the change proves itself (spec 11.8).
    private suspend fun written(call: AgentCall.Memory, outcome: MemoryOutcome.Written): Done {
        run.advisory("guidance", null) { run.ports.guidance.memory() }?.let(run::memoryChanged)
        val entries = Redacted.of(run.redactor, MemoryTexts.entries(outcome.ready))
        run.auditNote(call.tool, entries.text)
        val words = MemoryTexts.written(outcome.write)
        val last = "memory → ${words.removeSuffix(".")}"
        return Done(call.tool, result = words, summary = "Step ${run.replies}: $last.", last = last, progress = true, extra = entries, proves = true)
    }

    private fun done(call: AgentCall.Memory, words: String, progress: Boolean, last: String = "memory → ${words.removeSuffix(".")}"): Done =
        Done(call.tool, result = words, summary = "Step ${run.replies}: $last.", last = last, progress = progress)

    override fun toString(): String = "MemorySteps"
}
