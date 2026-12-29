package dev.kestrel.eval.command

import dev.kestrel.eval.device.DeviceKind
import dev.kestrel.eval.device.Refusal
import dev.kestrel.eval.report.PlannedRuns
import dev.kestrel.eval.report.SeriesKind
import dev.kestrel.eval.run.CreditBudget
import dev.kestrel.eval.run.DryScripts
import dev.kestrel.eval.run.EvaluationSession
import dev.kestrel.eval.run.FileToolAccess
import dev.kestrel.eval.run.LineWriter
import dev.kestrel.eval.run.RunOptions
import dev.kestrel.eval.task.FileTasks
import dev.kestrel.eval.task.FileTools
import dev.kestrel.eval.task.SessionRun
import dev.kestrel.eval.task.WebTasks

/** The number of runs of a task whose runs have a session each: live as its [SessionRun] says, and once without a model. */
object SessionPlan {
    fun of(runs: List<SessionRun>, live: Boolean): List<Pair<String, Int>> = runs.map { it.task.name to if (live) it.liveRuns else 1 }
}

/**
 * `web` (web research plan, Evaluation) and `files` (D56), each with `--device <serial> [--live] [--tasks <names>]
 * [--resume <results folder>] [--credit-budget <n>]` (spec 16.5 and 16.6): the tasks and the injection fixtures of [runs]
 * on a test AVD, with the scripted model on kestrel-api37 or a clean AVD, and live only on kestrel-api37, whose Copilot
 * profile the runs use ([Session.needs]). Each run has an evaluation session of its own with its task's network access and
 * file tools; Android's access for them is given and taken back by [FileToolAccess]. The folder
 * `eval-results\<device>-<kind>-<stamp>\` has the one lifecycle of a series ([SeriesRecorder]), with the egress check of a
 * live series. Returns 0 when no run failed and the egress check, if any, passed; else 1.
 */
class SessionRunsCommand(
    private val environment: Environment,
    private val command: Command.SessionRuns,
    private val kind: SeriesKind = command.kind,
    private val runs: List<SessionRun> = runsOf(command.kind),
) {
    fun execute(lines: (LineWriter) -> Unit): Int {
        val names = command.tasks
        if (names != null && names.isEmpty()) throw Refusal("--tasks names no task.")
        val unknown = names.orEmpty().filter { name -> runs.none { it.task.name == name } }
        if (unknown.isNotEmpty()) throw Refusal("The ${kind.wire} tasks have no task ${unknown.joinToString()}.")
        val chosen = names?.let { runs.filter { it.task.name in names } } ?: runs
        val live = command.live
        val session = Session(environment, command.device, Session.needs(live, chosen.map { it.task }))
        if (session.device.kind != DeviceKind.EMULATOR) throw Refusal("The ${kind.wire} tasks run on a test AVD only.")
        val plan = SessionPlan.of(chosen, live)
        val ask = SeriesAsk(
            live = live,
            runs = plan.maxOf { it.second },
            commit = SeriesRecorder.head(environment),
            kind = kind,
            plan = plan.map { PlannedRuns(it.first, it.second) },
            network = runs.maxOf { it.network },
        )
        val byName = runs.associateBy { it.task.name }
        val access = FileToolAccess(session.device, session.restores, environment.clock, session.work, session.preflight::waitListening)
        val recorder = SeriesRecorder(
            environment, egress = live,
            prepare = { todo ->
                val tasks = todo.map { byName.getValue(it.first).task }
                session.prepare(tasks, live, if (live) emptyList() else tasks.flatMap { it.dryRun!!.scripts }.distinct())
                if (todo.any { byName.getValue(it.first).files != FileTools.NONE }) access.start()
            },
            budget = command.creditBudget?.let(::CreditBudget),
        )
        return recorder.record(session, ask, Resume.folder(environment, command.resume)) { context ->
            lines(context.writer)
            context.todo.sumOf { (name, first) -> context.task(name, first) { task(session, context, access, byName.getValue(name), first) } }
        }
    }

    private fun task(session: Session, context: SeriesContext, access: FileToolAccess, run: SessionRun, first: Int): Int {
        val scripts = if (command.live) null else DryScripts.of(run.task.dryRun!!.scripts)
        var failures = 0
        for (number in first..context.runs(run.task.name)) {
            if (!context.allowsRun()) break
            if (run.files != FileTools.NONE) access.set(run.files == FileTools.ALLOWED)
            val files = run.files != FileTools.NONE
            val evaluation = session.evaluation(EvaluationSession.NONE, agentFree = if (files) FileTasks.FILES_APPS else emptyList(), network = run.network, files = files)
            val runner = session.runner(RunOptions(command.live), context.writer, evaluation, context.folder, context)
            failures += runner.runAll(run.task, scripts, runs = number, first = number)
            context.end(evaluation, rounds = runner.reachedRounds)
        }
        return failures
    }

    companion object {
        /** The tasks and fixtures of the series [kind]. */
        fun runsOf(kind: SeriesKind): List<SessionRun> = if (kind == SeriesKind.FILES) FileTasks.RUNS else WebTasks.RUNS
    }
}
