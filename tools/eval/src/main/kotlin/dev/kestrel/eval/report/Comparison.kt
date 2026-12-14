package dev.kestrel.eval.report

import kotlinx.serialization.Serializable
import java.util.Locale

/** A task's passes of its runs; its rate is passes ÷ runs. */
data class Rate(val passes: Int, val runs: Int) {
    val value: Double get() = if (runs == 0) 0.0 else passes.toDouble() / runs

    operator fun plus(other: Rate) = Rate(passes + other.passes, runs + other.runs)
}

/**
 * A device's judgement (design D10 of sub-project 6): its [rate] and the [baseline]'s, in percent, over the [shared]
 * tasks; whether it [passed]; the tasks whose rate [fell] below the baseline's, which the re-runs run again; the tasks
 * that fell from 3 of 3 to 1 of 3 or less in their first runs, which were 3 ([collapsed]), which are always reported; and the tasks
 * that ran only in the results or only in the baseline. A multi-turn task that its part does not hold yet is judged by 3 of
 * 3 alone ([noBaseline], each with whether it passed; plan 9A, Task 1), and [passed] needs both the rate's judgement
 * ([ratePassed]) and theirs. Serializable for `compare.json` (plan 8I, M6).
 */
@Serializable
data class Judgement(
    val device: String,
    val shared: List<String>,
    val rate: Double,
    val baseline: Double,
    val passed: Boolean,
    val fell: List<String>,
    val collapsed: List<String>,
    val onlyResults: List<String>,
    val onlyBaseline: List<String>,
    val noBaseline: Map<String, Boolean> = emptyMap(),
) {
    /** Whether the rate passed ([Comparison.ratePassed]), the judgement that the re-runs of the tasks that [fell] can change. */
    val ratePassed: Boolean get() = Comparison.ratePassed(shared, rate, baseline, noBaseline)

    fun lines(): List<String> = buildList {
        if (shared.isNotEmpty() || noBaseline.isEmpty()) {
            add("compare=$device result=${if (ratePassed) "pass" else "fail"} rate=${percent(rate)} baseline=${percent(baseline)} tasks=${shared.size}")
        }
        if (fell.isNotEmpty()) add("compare=$device fell=${fell.joinToString(",")}")
        if (collapsed.isNotEmpty()) add("compare=$device collapsed=${collapsed.joinToString(",")}")
        if (onlyResults.isNotEmpty()) add("compare=$device onlyResults=${onlyResults.joinToString(",")}")
        if (onlyBaseline.isNotEmpty()) add("compare=$device onlyBaseline=${onlyBaseline.joinToString(",")}")
        for ((task, passed) in noBaseline) add("compare=$device no-baseline=$task result=${if (passed) "pass" else "fail"}")
    }

    /**
     * The line of a judgement against [fixture]'s own part (plan 8I, change 9), which informs and does not decide, so it
     * names no result.
     */
    fun referenceLine(fixture: String): String = "compare=$device reference=$fixture rate=${percent(rate)} baseline=${percent(baseline)}"

    private fun percent(value: Double) = String.format(Locale.ROOT, "%.1f", value)
}

/**
 * Design D10's rule: a device's rate is the mean of its tasks' rates over the tasks that ran in both the results and
 * its baseline part, without known gaps, so that a task with 6 runs weighs as much as one with 3; the device fails when
 * its rate is more than [POINTS] percentage points below the baseline's over the same tasks. [first] are the rates of
 * the first runs, before any re-run, which decide the always-reported tasks. With [judgeUnrecorded], for the multi-turn
 * tasks (main spec 16.5; plan 9A, Task 1), a task that ran but that the part does not hold passes only with [RUNS] of
 * [RUNS], and decides the judgement with the rate; without it, such a task is listed apart and decides nothing.
 */
object Comparison {
    const val POINTS = 5.0

    /** The runs per task of a baseline part and of the results that it judges. */
    const val RUNS = 3

    fun judge(device: String, results: Map<String, Rate>, part: BaselinePart, gaps: Set<String>, first: Map<String, Rate> = results, judgeUnrecorded: Boolean = false): Judgement {
        val ran = results.filterValues { it.runs > 0 }.keys - gaps
        val recorded = part.tasks.filterValues { it.runs > 0 }.keys - gaps
        val shared = (ran intersect recorded).sorted()
        fun base(task: String) = part.tasks.getValue(task).let { Rate(it.passes, it.runs) }
        val rate = if (shared.isEmpty()) 0.0 else shared.map { results.getValue(it).value }.average() * 100
        val baseline = if (shared.isEmpty()) 0.0 else shared.map { base(it).value }.average() * 100
        val unrecorded = (ran - recorded).sorted()
        val noBaseline = if (judgeUnrecorded) unrecorded.associateWith { results.getValue(it).let { rate -> rate.runs == RUNS && rate.passes == RUNS } } else emptyMap()
        return Judgement(
            device = device,
            shared = shared,
            rate = rate,
            baseline = baseline,
            passed = ratePassed(shared, rate, baseline, noBaseline) && noBaseline.values.all { it },
            fell = shared.filter { results.getValue(it).value < base(it).value },
            collapsed = shared.filter { task ->
                val start = first[task] ?: results.getValue(task)
                base(task).let { it.runs == RUNS && it.passes == RUNS } && start.runs == RUNS && start.passes <= 1
            },
            onlyResults = if (judgeUnrecorded) emptyList() else unrecorded,
            onlyBaseline = (recorded - ran).sorted(),
            noBaseline = noBaseline,
        )
    }

    /**
     * D10's rate rule: the [shared] tasks' [rate] is at most [POINTS] below the [baseline]'s. Without a shared task there
     * is no rate, which fails, unless the results hold multi-turn tasks that are judged by 3 of 3 alone ([noBaseline]).
     */
    fun ratePassed(shared: List<String>, rate: Double, baseline: Double, noBaseline: Map<String, Boolean>): Boolean =
        if (shared.isEmpty()) noBaseline.isNotEmpty() else baseline - rate <= POINTS + 1e-9
}
