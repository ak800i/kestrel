package dev.kestrel.eval.report

import dev.kestrel.eval.device.Refusal
import dev.kestrel.eval.run.EvaluationSession
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.nio.file.Files
import java.nio.file.Path

/**
 * A task's savings with `assist` against `none` (main spec 22.9.2; plan 8I, Task 5): the passes of each series over the
 * same [runs], and the deltas, `assist` less `none`, of the mean steps and working time, of the tokens and the AI Credits
 * that the runs spent, and of the mean tokens of 22.9.4's guidance and standing block. [creditsDelta] is null when a run's
 * credits are unknown, so that it is never too low; the 22.9.4 deltas are null when a series' lines do not hold the counts.
 */
@Serializable
data class TaskSavings(
    val task: String,
    val passesNone: Int,
    val passesAssist: Int,
    val runs: Int,
    val stepsDelta: Double,
    val workMsDelta: Double,
    val inputTokensDelta: Long,
    val outputTokensDelta: Long,
    val creditsDelta: Double?,
    val guidanceTokensDelta: Double?,
    val standingTokensDelta: Double?,
)

/**
 * The savings of a device's `assist` series against its `none` series (main spec 22.9.2: they inform and do not decide),
 * per task, which both series must have run, and their [totals]: the passes, runs, tokens and credits add up, and each mean's delta is
 * the mean of the tasks' deltas, so that each task weighs as one, as in the judgement's rate. [datamarking] is the state
 * of the switch that the runs of both series used.
 */
@Serializable
data class Savings(val device: String, val multiTurn: Boolean, val datamarking: Boolean?, val tasks: List<TaskSavings>, val totals: TaskSavings) {
    fun write(folder: Path) {
        Files.writeString(folder.resolve(FILE), JSON.encodeToString(serializer(), this) + "\n")
    }

    companion object {
        const val FILE = "savings.json"
        private val JSON = Json { prettyPrint = true }
    }
}

/**
 * The one rule of the savings (plan 8I, Task 5; I2): only two live series that differ in nothing but their fixture compare,
 * the `none` series of the fixture `none` against another fixture's: one device, one model, one Kestrel install by change
 * 11's [BuildRule], one datamarking state and one kind, the suite's or the multi-turn tasks'.
 */
object SavingsReport {
    fun of(none: SeriesFiles, assist: SeriesFiles, builds: BuildRule = BuildRule.ONE_INSTALL): Savings =
        of(SeriesRuns.merge(listOf(none)), SeriesRuns.merge(listOf(assist)), builds)

    fun of(none: Merged, assist: Merged, builds: BuildRule = BuildRule.ONE_INSTALL): Savings {
        refuseOther(none, assist, builds)
        val a = assist.report.tasks.filter { it.runs > 0 }.associateBy { it.task }
        val n = none.report.tasks.filter { it.runs > 0 }
        val ran = n.map { it.task }.toSet()
        val unshared = ((ran - a.keys) + (a.keys - ran)).sorted()
        if (unshared.isNotEmpty()) {
            throw Refusal("Only one of the series ran ${unshared.joinToString()}; the savings compare the same tasks, so give series that both ran them.")
        }
        val tasks = n.map { base ->
            val with = a.getValue(base.task)
            if (with.runs != base.runs) {
                throw Refusal("${base.task} ran ${base.runs} times with none and ${with.runs} times with ${assist.report.customizations}; the savings compare the same runs.")
            }
            TaskSavings(
                task = base.task,
                passesNone = base.passes,
                passesAssist = with.passes,
                runs = base.runs,
                stepsDelta = with.meanSteps - base.meanSteps,
                workMsDelta = with.meanWorkMs - base.meanWorkMs,
                inputTokensDelta = with.tokens.input - base.tokens.input,
                outputTokensDelta = with.tokens.output - base.tokens.output,
                creditsDelta = (with.credits - base.credits).takeIf { with.unknownCredits == 0 && base.unknownCredits == 0 },
                guidanceTokensDelta = delta(base.meanGuidanceTokens, with.meanGuidanceTokens),
                standingTokensDelta = delta(base.meanStandingTokens, with.meanStandingTokens),
            )
        }
        val totals = TaskSavings(
            task = TOTAL,
            passesNone = tasks.sumOf { it.passesNone },
            passesAssist = tasks.sumOf { it.passesAssist },
            runs = tasks.sumOf { it.runs },
            stepsDelta = mean(tasks.map { it.stepsDelta }) ?: 0.0,
            workMsDelta = mean(tasks.map { it.workMsDelta }) ?: 0.0,
            inputTokensDelta = tasks.sumOf { it.inputTokensDelta },
            outputTokensDelta = tasks.sumOf { it.outputTokensDelta },
            creditsDelta = tasks.mapNotNull { it.creditsDelta }.takeIf { it.size == tasks.size }?.sum(),
            guidanceTokensDelta = mean(tasks.mapNotNull { it.guidanceTokensDelta }),
            standingTokensDelta = mean(tasks.mapNotNull { it.standingTokensDelta }),
        )
        return Savings(none.report.device, none.report.multiTurn, none.datamarkingState, tasks, totals)
    }

    /** The name of the totals' line. */
    const val TOTAL = "total"

    /** The kinds of series whose savings compare: the suite's and the multi-turn tasks' (main spec 22.9.2). */
    private val KINDS = setOf(SeriesKind.SUITE, SeriesKind.MULTI_TURN)

    private fun delta(none: Double?, assist: Double?): Double? = if (none == null || assist == null) null else assist - none

    private fun mean(values: List<Double>): Double? = values.takeIf { it.isNotEmpty() }?.average()

    private fun refuseOther(none: Merged, assist: Merged, builds: BuildRule) {
        val n = none.report
        val a = assist.report
        fun refuse(why: String): Nothing = throw Refusal("The savings compare a none series with an assist series that differs from it only in its files: $why.")
        if (!n.live || !a.live) refuse("a series did not run live")
        if (n.customizations != EvaluationSession.NONE) refuse("the first series ran with the customizations ${n.customizations}, not none")
        if (a.customizations == EvaluationSession.NONE) refuse("the second series ran with no customizations")
        if (n.device != a.device) refuse("the series ran on ${n.device} and on ${a.device}")
        if (none.kind != assist.kind) refuse("they hold series of the kind ${none.kind.wire} and of the kind ${assist.kind.wire}")
        if (none.kind !in KINDS) refuse("they hold series of the kind ${none.kind.wire}, and the savings compare the suite or the multi-turn tasks")
        val state = none.datamarkingState
        if (state == null || state != assist.datamarkingState) {
            refuse("the series' runs used datamarking ${SeriesRuns.state(state)} and ${SeriesRuns.state(assist.datamarkingState)}, and the savings compare one known state")
        }
        if (n.model != a.model) refuse("the series used the model ${n.model} and the model ${a.model}")
        builds.problem(none.kestrel, assist.kestrel)?.let { refuse(it) }
    }
}
