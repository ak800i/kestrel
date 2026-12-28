package dev.kestrel.eval.command

import dev.kestrel.eval.device.Refusal
import dev.kestrel.eval.report.Baseline
import dev.kestrel.eval.report.BaselinePart
import dev.kestrel.eval.report.CompareRecord
import dev.kestrel.eval.report.Comparison
import dev.kestrel.eval.report.Judgement
import dev.kestrel.eval.report.Merged
import dev.kestrel.eval.report.Rate
import dev.kestrel.eval.report.Report
import dev.kestrel.eval.report.SeriesFiles
import dev.kestrel.eval.report.SeriesRuns
import dev.kestrel.eval.run.CreditBudget
import dev.kestrel.eval.run.Datamarking
import dev.kestrel.eval.run.EvaluationSession
import dev.kestrel.eval.run.SeriesNetwork
import dev.kestrel.eval.task.Catalogue
import java.util.Locale

/**
 * `compare <series>… [--rerun --device <serial>]` (design D2 and D10 of sub-project 6; plan 8I, changes 9 and 13): each
 * series, one results folder or several joined by `+`, is merged by [SeriesRuns.merge] and its live runs are judged against
 * its device's part of `eval\baseline.json` of the fixture `none`, the baselines of sub-projects 6 and 7, by 22.9.2's rule
 * also for a series of another fixture, whose line says `fixture=<f> against=none`; one `compare=<label> …` line per
 * finding, and with several series the total of all. Only suites of D10's 3 runs per task are judged; a known gap may run
 * fewer. With `--rerun`, a series that fails prints its first judgement, runs the tasks whose rate fell 3 more times live
 * ([rerun], a new folder beside the first, with the series' credit [budget]; m1), and is judged again on the 6 runs;
 * re-runs on another device than the series', or of another model than the device's part, or another fixture or another
 * datamarking state than the series' (plan 8I, Task 5 recheck), are refused, and a series whose folders name no state is
 * refused before its re-runs spend anything. Results of another model than the device's part, or than a task's own entry in
 * it, are refused, with the way to record a new part or entry. A multi-turn task that the part does not hold yet is judged
 * by 3 of 3 alone, on a line `compare=<label> no-baseline=<task> result=…`, and is not run again (plan 9A, Task 1). A
 * series whose egress check failed or was not judged, the first runs' or the re-runs', fails too, and so does one without
 * an egress result, because every live series captures, so such a series was never captured. The re-runs of a series that
 * `--datamarking` ran run with the same switch, and a line names the series' datamarking and the part's (plan 6C). Where
 * the baseline holds the fixture's own part, a `reference=` line judges the series against it too, which informs and does
 * not decide. Each series' judgement is written as `compare.json` ([CompareRecord]) into its newest folder. Returns 0 when
 * every series passed, else 1.
 */
class CompareCommand(
    private val environment: Environment,
    private val command: Command.Compare,
    /** The credit budget of the series that `suite --compare` judges (plan 8I, Task 5; m1), which its live re-runs spend; null for none. */
    private val budget: CreditBudget? = null,
    /** The re-runs for the tests: the device's serial, the tasks, and the series' first report, whose switches they keep. */
    private val rerun: ((String, List<String>, Report) -> SeriesFiles)? = null,
) {
    fun execute(): Int {
        val baseline = Baseline.read(environment.root.resolve("eval").resolve("baseline.json"))
        val series = command.series.map { folders -> SeriesRuns.merge(folders.map { SeriesFiles.read(environment.root.resolve(it)) }) }
        var failed = false
        for (merged in series) if (!judge(merged, baseline)) failed = true
        if (series.size > 1) {
            val reports = series.map { it.report }
            val credits = String.format(Locale.ROOT, "%.2f", reports.sumOf { it.totals.credits })
            environment.out.println("compare=total passes=${reports.sumOf { it.totals.passes }} runs=${reports.sumOf { it.totals.runs }} credits=$credits")
        }
        return if (failed) 1 else 0
    }

    /** Judges one [merged] series against [baseline], writes its `compare.json`, and returns whether it passed. */
    private fun judge(merged: Merged, baseline: Baseline): Boolean {
        val report = merged.report
        if (!report.live) throw Refusal("compare judges live results only, and ${report.device}'s were not live.")
        val network = merged.newest.call.network
        if (network != SeriesNetwork.RESTRICTED) throw Refusal("compare judges series with ${SeriesNetwork.RESTRICTED.word} network access, as the baseline's, and ${report.device}'s ran with ${network.word}.")
        val label = if (report.multiTurn) "${report.device}-multi-turn" else report.device
        val fixture = report.customizations
        // The main spec's 16.5 and 22.9.2: a series is judged against its device's part of none, the multi-turn tasks against
        // its multi-turn part.
        val part = baseline.part(report.device, report.multiTurn, EvaluationSession.NONE)
            ?: throw Refusal("eval\\baseline.json has no ${partName(report)} for ${report.device}; record one with ${record(report)}.")
        refuseOtherModel(report, part)
        for (gone in merged.superseded) {
            environment.out.println("compare=$label superseded=${gone.folder} by=${gone.by} tasks=${gone.tasks.joinToString(",")} runs=${gone.runs}")
        }
        if (fixture != EvaluationSession.NONE) environment.out.println("compare=$label fixture=$fixture against=${EvaluationSession.NONE}")
        // Plan 6C: a series with datamarking is judged against a part without it, and this line says so.
        if (report.datamarking != null || part.datamarking != null) {
            // A part from before plan 6C ran a Kestrel that had no datamarking.
            val recorded = Datamarking.word(part.datamarking == true)
            environment.out.println("compare=$label datamarking=${Datamarking.choiceWord(report.datamarking)} baselineDatamarking=$recorded")
        }
        val other = report.tasks.firstOrNull { it.task !in GAPS && it.runs + it.skipped.values.sum() != Comparison.RUNS }
        if (other != null) {
            throw Refusal(
                "compare judges suites of design D10's ${Comparison.RUNS} runs per task, and ${report.device}'s results ran ${other.task} " +
                    "${other.runs + other.skipped.values.sum()} times.",
            )
        }
        val rates = report.tasks.associate { it.task to Rate(it.passes, it.runs) }
        var passed = !egressFailed(report)
        // The main spec's 16.5: a multi-turn task that the part does not hold yet is judged by 3 of 3 alone (plan 9A, Task 1).
        val first = Comparison.judge(label, rates, part, GAPS, judgeUnrecorded = report.multiTurn)
        var final = first
        var finalRates = rates
        var again: SeriesFiles? = null
        val device = command.device
        // Re-runs can bring back only the rate, so a series whose rate passed is not run again.
        if (!first.ratePassed && command.rerun && device != null && first.fell.isNotEmpty()) {
            // Shown before the re-runs, so that a refusal, a spent budget or Ctrl+C during them still leaves the first judgement.
            first.lines().forEach { environment.out.println(it) }
            // The re-runs join the series' rates only under its datamarking state, so a series that does not know it is
            // refused before they spend any credit (plan 8I, Task 5 recheck m5).
            val state = merged.datamarkingState
                ?: throw Refusal("${report.device}'s series names no datamarking state that its re-runs could share; run a new series.")
            environment.out.println("compare=$label rerun=${first.fell.joinToString(",")} runs=${Comparison.RUNS}")
            val reruns = rerun?.invoke(device, first.fell, report) ?: liveRerun(device, first.fell, report, state)
            again = reruns
            val more = reruns.report
            if (more.device != report.device) throw refusedDevice(more.device, report.device)
            refuseOtherModel(more, part)
            // Plan 8I, Task 5 recheck: the re-runs' rates join the series' only under the series' datamarking state.
            if (reruns.call.datamarkingState != state) {
                throw Refusal(
                    "${report.device}'s re-runs ran with datamarking ${SeriesRuns.state(reruns.call.datamarkingState)}, and its series with " +
                        "${Datamarking.word(state)}; re-run under the series' own.",
                )
            }
            if (more.customizations != fixture) {
                throw Refusal("${report.device}'s re-runs ran with the customizations ${more.customizations}, and its series with $fixture; re-run with the series' own.")
            }
            if (egressFailed(more)) passed = false
            val added = more.tasks.associate { it.task to Rate(it.passes, it.runs) }
            finalRates = rates.mapValues { (task, rate) -> added[task]?.let { rate + it } ?: rate }
            final = Comparison.judge(label, finalRates, part, GAPS, rates, judgeUnrecorded = report.multiTurn)
        }
        final.lines().forEach { environment.out.println(it) }
        val reference = reference(baseline, report, label, finalRates, rates)
        val egress = SeriesRuns.egress(listOf(report.egress) + listOfNotNull(again).map { it.report.egress })
        CompareRecord(
            folders = merged.folders.map { it.name } + listOfNotNull(again?.name), label = label, against = EvaluationSession.NONE, first = first, final = final,
            rerunFolder = again?.name, egress = egress, reference = reference,
        ).write(merged.newest.folder)
        return passed && final.passed
    }

    /**
     * The series' judgement against its fixture's own part (plan 8I, change 9), when the baseline holds one of the same
     * model, printed as a line that informs and does not decide; null for the fixture `none` and without such a part.
     */
    private fun reference(baseline: Baseline, report: Report, label: String, rates: Map<String, Rate>, first: Map<String, Rate>): Judgement? {
        val fixture = report.customizations
        if (fixture == EvaluationSession.NONE) return null
        val part = baseline.part(report.device, report.multiTurn, fixture) ?: return null
        val other = part.otherModel(report)
        if (other != null) {
            environment.out.println("compare=$label reference=$fixture model=${part.modelOf(other)}")
            return null
        }
        return Comparison.judge(label, rates, part, GAPS, first, judgeUnrecorded = report.multiTurn).also { environment.out.println(it.referenceLine(fixture)) }
    }

    /**
     * The re-runs: [tasks] 3 more times live on [serial], into a new results folder, of the suite's or of the multi-turn
     * tasks, with the [first] runs' datamarking and fixture, spending the series' credit [budget]. A device of another kind
     * than the first runs', and a datamarking state other than the series' [state], are refused before any run.
     */
    private fun liveRerun(serial: String, tasks: List<String>, first: Report, state: Boolean): SeriesFiles {
        val folder = first.device
        val multiTurn = first.multiTurn
        val series = SeriesCommand(
            environment, SeriesCommand.SUITE, live = true, runs = 3, multiTurn = multiTurn, datamarking = first.datamarking, customizations = first.customizations,
            budget = budget, expectedState = state,
        ) { kind ->
            if (kind.folder != folder) throw refusedDevice(kind.folder, folder)
            (if (multiTurn) Catalogue.multiTurn(kind, live = true) else Catalogue.suite(kind, live = true)).filter { it.name in tasks }
        }
        series.execute(serial) {}
        return SeriesFiles.read(series.folder ?: throw IllegalStateException("The re-runs wrote no report."))
    }

    private fun refusedDevice(device: String, folder: String) =
        Refusal("compare --rerun's device is $device, and the results folder's is $folder; give --device the serial of $folder.")

    /**
     * Whether [report]'s egress check (design D11) failed, was not judged, or is missing, which fails the comparison
     * whatever the rates: [execute] judges live reports only, and a live report without the check's result is unknown.
     */
    private fun egressFailed(report: Report): Boolean {
        val egress = report.egress
        if (egress == null) {
            environment.out.println("compare=${report.device} egress=unknown")
            return true
        }
        if (egress.passed) return false
        environment.out.println("compare=${report.device} egress=fail connections=${egress.connections} failures=${egress.failures} unknown=${egress.unknown}")
        return true
    }

    /**
     * Results, the first or the re-runs', of another model than [part]'s for a task that ran, which D10 does not compare:
     * the part's own model, or the entry's where a task was recorded apart (plan 9A, Task 1), which is recorded again apart.
     */
    private fun refuseOtherModel(report: Report, part: BaselinePart) {
        val task = part.otherModel(report) ?: return
        val entry = part.tasks.getValue(task)
        if (entry.model == null) {
            throw Refusal("${report.device}'s results used the model ${report.model}, and its baseline ${partName(report)} ${part.model}; record a new one with ${record(report)}.")
        }
        throw Refusal(
            "${report.device}'s results used the model ${report.model}, and the entry of $task in its baseline ${partName(report)} ${entry.model}; " +
                "record a new one with ${record(report, task)}.",
        )
    }

    /** The baseline's part that [report] is judged against: the device's part, or its multi-turn part. */
    private fun partName(report: Report) = if (report.multiTurn) "multi-turn part" else "part"

    /** The command that records that part, or only [task]'s entry in it. */
    private fun record(report: Report, task: String? = null) =
        "scripts\\eval.ps1 suite --device <serial> --live${if (report.multiTurn) " --multi-turn" else ""}${task?.let { " --tasks $it" }.orEmpty()} --record-baseline"

    private companion object {
        val GAPS = Catalogue.ALL.filter { it.gap != null }.map { it.name }.toSet()
    }
}
