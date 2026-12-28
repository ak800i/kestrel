package dev.kestrel.eval.command

import dev.kestrel.eval.device.DeviceKind
import dev.kestrel.eval.device.Refusal
import dev.kestrel.eval.report.PlannedRuns
import dev.kestrel.eval.report.SeriesKind
import dev.kestrel.eval.run.CreditBudget
import dev.kestrel.eval.run.DryScripts
import dev.kestrel.eval.run.EvaluationSession
import dev.kestrel.eval.run.LineWriter
import dev.kestrel.eval.run.RunOptions
import dev.kestrel.eval.run.SeriesNetwork
import dev.kestrel.eval.task.WebRun
import dev.kestrel.eval.task.WebTasks

/** The number of runs of a web task: live as its [WebRun] says, and once without a model. */
object WebPlan {
    fun of(runs: List<WebRun>, live: Boolean): List<Pair<String, Int>> = runs.map { it.task.name to if (live) it.liveRuns else 1 }
}

/**
 * `web --device <serial> [--live] [--tasks <names>] [--resume <results folder>] [--credit-budget <n>]` (web research plan,
 * Evaluation; spec 16.5 and 16.6): the web tasks and the injection fixtures of [WebTasks] on a test AVD, with the scripted
 * model on kestrel-api37 or a clean AVD, and live only on kestrel-api37, whose Copilot profile the runs use
 * ([Session.needs]). Each run has an evaluation session of its own with its task's network access. The folder
 * `eval-results\<device>-web-<stamp>\` has the one lifecycle of a series ([SeriesRecorder]), with the egress check of a live
 * series. Returns 0 when no run failed and the egress check, if any, passed; else 1.
 */
class WebCommand(private val environment: Environment, private val command: Command.Web, private val runs: List<WebRun> = WebTasks.RUNS) {
    fun execute(lines: (LineWriter) -> Unit): Int {
        val names = command.tasks
        if (names != null && names.isEmpty()) throw Refusal("--tasks names no task.")
        val unknown = names.orEmpty().filter { name -> runs.none { it.task.name == name } }
        if (unknown.isNotEmpty()) throw Refusal("The web tasks have no task ${unknown.joinToString()}.")
        val chosen = names?.let { runs.filter { it.task.name in names } } ?: runs
        val live = command.live
        val session = Session(environment, command.device, Session.needs(live, chosen.map { it.task }))
        if (session.device.kind != DeviceKind.EMULATOR) throw Refusal("The web tasks run on a test AVD only.")
        val plan = WebPlan.of(chosen, live)
        val ask = SeriesAsk(
            live = live,
            runs = plan.maxOf { it.second },
            commit = SeriesRecorder.head(environment),
            kind = SeriesKind.WEB,
            plan = plan.map { PlannedRuns(it.first, it.second) },
            network = SeriesNetwork.FULL,
        )
        val byName = runs.associateBy { it.task.name }
        val recorder = SeriesRecorder(
            environment, egress = live,
            prepare = { todo ->
                val tasks = todo.map { byName.getValue(it.first).task }
                session.prepare(tasks, live, if (live) emptyList() else tasks.flatMap { it.dryRun!!.scripts }.distinct())
            },
            budget = command.creditBudget?.let(::CreditBudget),
        )
        return recorder.record(session, ask, Resume.folder(environment, command.resume)) { context ->
            lines(context.writer)
            context.todo.sumOf { (name, first) -> context.task(name, first) { task(session, context, byName.getValue(name), first) } }
        }
    }

    private fun task(session: Session, context: SeriesContext, run: WebRun, first: Int): Int {
        val scripts = if (command.live) null else DryScripts.of(run.task.dryRun!!.scripts)
        var failures = 0
        for (number in first..context.runs(run.task.name)) {
            if (!context.allowsRun()) break
            val evaluation = session.evaluation(EvaluationSession.NONE, network = run.network)
            val runner = session.runner(RunOptions(command.live), context.writer, evaluation, context.folder, context)
            failures += runner.runAll(run.task, scripts, runs = number, first = number)
            context.end(evaluation, rounds = runner.reachedRounds)
        }
        return failures
    }
}
