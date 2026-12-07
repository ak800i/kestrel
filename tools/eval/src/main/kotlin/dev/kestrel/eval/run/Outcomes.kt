package dev.kestrel.eval.run

import dev.kestrel.eval.hook.HookAnswer
import java.util.Locale

/**
 * The run's commands' ends as one agent-task answer (design 14.4 of sub-project 7), so that a run's line keeps
 * task-check.ps1's form whatever the number of its commands: the end is the first end of an earlier command that its turn
 * did not expect, else the last command's, which the task's verdict judges; the steps, the working time, the AI Credits,
 * the counts of confirmed and unconfirmed actions, shared items and test mode's decisions, the tokens, and the owner's
 * touches and signals are sums; the model is the last that a command named; spec 22.9.4's counts are joined by
 * [ContextCounts.ofCommand] when every command answered them, and left out otherwise (plan 8I), and the context that their
 * pins named by [PinContext.ofCommand] (plan 8I, Task 4). A run of one command keeps its command's
 * answer as it is. Null while a command's end is not read, as for a run of one command whose end the run did not read.
 */
object Outcomes {
    private val SUMS = listOf("steps", "workMs", "confirmed", "unconfirmed", "shareItems", "beforeTestMode", "in", "out", "cacheRead", "cacheWrite", "ownerTouches", "signals")

    fun merge(commands: List<SentCommand>): HookAnswer? {
        val deciding = deciding(commands) ?: return null
        val answers = commands.mapNotNull { it.answer }
        if (answers.size == 1) return answers.single()
        val end = deciding.answer?.get("end") ?: "none"
        val credits = String.format(Locale.ROOT, "%.2f", answers.sumOf { it["credits"]?.toDoubleOrNull() ?: 0.0 })
        val model = answers.mapNotNull { it["model"] }.lastOrNull { it != "none" } ?: "none"
        val sums = SUMS.joinToString(" ") { field -> "$field=${answers.sumOf { it[field]?.toLongOrNull() ?: 0L }}" }
        // Spec 22.9.4 (plan 8I, change 8): the run's counts by their own rule, only when every command answered them.
        val counts = answers.map(ContextCounts::of).let { all -> if (null in all) null else ContextCounts.ofCommand(all.filterNotNull()) }
        // Spec 22.9.1 (plan 8I, change 7): the context that the run's commands ran in, by its one rule.
        val context = PinContext.ofCommand(answers.map(PinContext::of))
        return HookAnswer(
            "state=done end=$end credits=$credits model=$model $sums" + counts?.let { " ${it.wire()}" }.orEmpty() +
                context?.let { " ${PinContext.FIELD}=${it.wire}" }.orEmpty(),
        )
    }

    /**
     * The steps of the run's [commands] for the detail line (spec 16.5): each command's `path=` as agent-task answered it,
     * in the commands' order and joined by `|`, with `none` for a command whose end the run did not read; `none` for a run
     * without a command.
     */
    fun path(commands: List<SentCommand>): String =
        commands.joinToString("|") { it.answer?.get("path") ?: NONE }.ifEmpty { NONE }

    private const val NONE = "none"

    /**
     * The command whose end the merged answer carries: the first earlier command whose end its turn did not expect, else
     * the last; null while a command's end is not read, or without a command.
     */
    fun deciding(commands: List<SentCommand>): SentCommand? {
        if (commands.any { it.open }) return null
        val ended = commands.filter { it.answer != null }
        return ended.dropLast(1).firstOrNull { it.expected != null && it.answer?.get("end") != it.expected } ?: ended.lastOrNull()
    }
}
