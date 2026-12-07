package dev.kestrel.eval.command

import dev.kestrel.eval.report.Savings
import dev.kestrel.eval.report.SavingsReport
import dev.kestrel.eval.report.SeriesFiles
import dev.kestrel.eval.report.SeriesRuns
import dev.kestrel.eval.report.TaskSavings
import java.util.Locale

/**
 * `savings <none series> <assist series>` (main spec 22.9.2; plan 8I, Task 5): the savings of a device's series with a
 * fixture's files against its series without them, each series one results folder or several joined by `+`, merged by
 * [SeriesRuns.merge], by [SavingsReport]'s one rule; written as `savings.json` into the assist series' newest folder, with
 * one line per task and one for the total, which inform and decide nothing. Returns 0.
 */
class SavingsCommand(private val environment: Environment, private val command: Command.Savings) {
    fun execute(): Int {
        val none = SeriesRuns.merge(command.none.map { SeriesFiles.read(environment.root.resolve(it)) })
        val assist = SeriesRuns.merge(command.assist.map { SeriesFiles.read(environment.root.resolve(it)) })
        val savings = SavingsReport.of(none, assist)
        val folder = assist.newest.folder
        savings.write(folder)
        (savings.tasks + savings.totals).forEach { environment.out.println(line(it)) }
        environment.out.println("The savings are in ${folder.resolve(Savings.FILE)}.")
        return 0
    }

    private fun line(task: TaskSavings): String =
        "savings=${task.task} passesNone=${task.passesNone} passesAssist=${task.passesAssist} runs=${task.runs} steps=${signed(task.stepsDelta, 1)} " +
            "workMs=${signed(task.workMsDelta, 0)} in=${signed(task.inputTokensDelta)} out=${signed(task.outputTokensDelta)} credits=${signed(task.creditsDelta, 2)} " +
            "guidanceTokens=${signed(task.guidanceTokensDelta, 1)} standingTokens=${signed(task.standingTokensDelta, 1)}"

    private fun signed(value: Double?, decimals: Int): String = value?.let { String.format(Locale.ROOT, "%+.${decimals}f", it) } ?: UNKNOWN

    private fun signed(value: Long): String = String.format(Locale.ROOT, "%+d", value)

    private companion object {
        const val UNKNOWN = "unknown"
    }
}
