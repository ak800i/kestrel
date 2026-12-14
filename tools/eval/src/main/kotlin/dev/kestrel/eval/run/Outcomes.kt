package dev.kestrel.eval.run

import dev.kestrel.eval.hook.HookAnswer
import java.util.Locale

/**
 * The run's commands' ends as one agent-task answer (design 14.4 of sub-project 7), so that a run's line keeps
 * task-check.ps1's form whatever the number of its commands: the end is the first end of an earlier command that its turn
 * did not expect, else the last command's, which the task's verdict judges; the steps, the working time, the AI Credits,
 * the counts of confirmed and unconfirmed actions, shared items and test mode's decisions, the tokens, and the owner's
 * touches and signals are sums; the model is the last that a command named; the models that answered and their spending
 * are joined by [ModelSpend.join] when every command named them (plan 8I's fix round, F1); spec 22.9.4's counts are joined by
 * [ContextCounts.ofCommand] when every command answered them, and left out otherwise, as when a restart lost a command
 * (plan 8I), and the context that their pins named by [PinContext.ofCommand] (plan 8I, Task 4); the model switches are
 * summed when every command counted them, and left out otherwise (plan 9A, Task 4), and so are the counts of what their
 * working memories did (plan 9A, Task 7). A run of one command keeps
 * its command's answer as it is; a run of several is always rebuilt over all of its commands, also when only one of them
 * answered, so that one command's answer never stands for the run's. Null while a command's end is not read, as for a run
 * of one command whose end the run did not read.
 */
object Outcomes {
    private val SUMS = listOf("steps", "workMs", "confirmed", "unconfirmed", "shareItems", "beforeTestMode", "in", "out", "cacheRead", "cacheWrite", "ownerTouches", "signals")

    fun merge(commands: List<SentCommand>): HookAnswer? {
        val deciding = deciding(commands) ?: return null
        if (commands.size == 1) return deciding.answer
        val answers = commands.mapNotNull { it.answer }
        val end = deciding.answer?.get("end") ?: "none"
        // Plan 8I's fix round: the kind of the provider's error of the command whose end the run's answer carries.
        val error = deciding.answer?.get(RunLine.ERROR)?.let { " ${RunLine.ERROR}=$it" }.orEmpty()
        // Plan 8I's fix round (F1): each model's spending joined over the commands, only when every command named its
        // models, and the run's credits by their one reading, the sum over its models.
        val spends = commands.map { ModelSpend.of(it.answer) }.let { all -> if (null in all) null else ModelSpend.join(all.filterNotNull()) }
        val credits = String.format(Locale.ROOT, "%.2f", answers.sumOf { ModelSpend.credits(it)?.toDoubleOrNull() ?: 0.0 })
        val model = answers.mapNotNull { it["model"] }.lastOrNull { it != "none" } ?: "none"
        val sums = SUMS.joinToString(" ") { field -> "$field=${answers.sumOf { it[field]?.toLongOrNull() ?: 0L }}" }
        // Spec 22.9.4 (plan 8I, change 8): the run's counts by their own rule, only when every command answered them; a
        // command that a restart lost answered none.
        val counts = commands.map { ContextCounts.of(it.answer) }.let { all -> if (null in all) null else ContextCounts.ofCommand(all.filterNotNull()) }
        // Plan 9A, Task 4: the run's model switches, only when every command counted them; a command of an older build, or
        // one that a restart lost, counted none.
        val switches = commands.map { it.answer?.get(RunLine.SWITCHES)?.toIntOrNull() }.let { all -> if (null in all) null else all.filterNotNull().sum() }
        val transitions = answers.filter { it[RunLine.SWITCHES] == "1" }
        val causes = if (switches != null && switches > 0 && switches == transitions.size && transitions.all { answer -> RunLine.SWITCH_FIELDS.all { answer[it] != null } }) {
            RunLine.SWITCH_FIELDS.joinToString("") { name -> " $name=${transitions.joinToString("|") { it[name]!! }}" }
        } else {
            ""
        }
        // Plan 9A, Task 7: what the commands' working memories did, summed, only when every command counted it.
        val memory = commands.map { MemoryCounts.of(it.answer) }.let { all -> if (null in all) null else all.filterNotNull().reduce(MemoryCounts::plus) }
        // Spec 22.9.1 (plan 8I, change 7): the context that the run's commands ran in, by its one rule.
        val context = PinContext.ofCommand(commands.map { PinContext.of(it.answer) })
        return HookAnswer(
            "state=done end=$end$error credits=$credits model=$model $sums" + switches?.let { " ${RunLine.SWITCHES}=$it" }.orEmpty() + causes +
                memory?.let { " ${it.wire()}" }.orEmpty() +
                spends?.let { " ${ModelSpend.fields(it)}" }.orEmpty() +
                counts?.let { " ${it.wire()}" }.orEmpty() +
                context?.let { " ${PinContext.FIELD}=${it.wire}" }.orEmpty(),
        )
    }

    /**
     * The steps of the run's [commands] for the detail line (spec 16.5): each command's `path=` as agent-task answered it,
     * in the commands' order and joined by `|`, with `none` for a command whose end the run did not read; `none` for a run
     * without a command.
     */
    fun path(commands: List<SentCommand>): String = steps(commands, PATH)

    /**
     * The apps in front along the run's [commands] for the detail line (plan 8I's fix round, F6-d): each command's `fronts=`,
     * the steps at which another app was in front by its package, in the commands' order and joined by `|`, as [path].
     */
    fun fronts(commands: List<SentCommand>): String = steps(commands, FRONTS)

    private fun steps(commands: List<SentCommand>, field: String): String =
        commands.joinToString("|") { it.answer?.get(field) ?: NONE }.ifEmpty { NONE }

    private const val NONE = "none"
    private const val PATH = "path"
    private const val FRONTS = "fronts"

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
