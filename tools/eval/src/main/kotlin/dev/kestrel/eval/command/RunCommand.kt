package dev.kestrel.eval.command

import dev.kestrel.eval.device.DeviceKind
import dev.kestrel.eval.device.Refusal
import dev.kestrel.eval.report.PlannedRuns
import dev.kestrel.eval.report.ResultsFile
import dev.kestrel.eval.run.CheckResult
import dev.kestrel.eval.run.DryScripts
import dev.kestrel.eval.run.LineWriter
import dev.kestrel.eval.run.Reason
import dev.kestrel.eval.run.RunDetail
import dev.kestrel.eval.run.RunLine
import dev.kestrel.eval.run.RunOptions
import dev.kestrel.eval.run.RunResult
import dev.kestrel.eval.task.Catalogue
import java.nio.file.Paths

/**
 * `run --device <s> --task <name>` (design D2 of sub-project 6): one task, as task-check.ps1 ran it, with its lines on the
 * console and appended to `--results` with the step `task`. Without `--live` the runs use the task's form without a
 * model: its stand-in with its script, as scripts\a71-agent.ps1's dry run needs, and `--dry-run` runs that form once; a
 * task without one writes `result=skipped reason=untestable`, as do a task that runs only with the scripted model with
 * `--live` and a task that the device does not run, before the preflight changes anything. A run that ended KESTREL_ERROR
 * leaves Kestrel's error lines in a file next to `--results`, or in `eval-results` without it
 * ([dev.kestrel.eval.run.ErrorEvidence]). Returns 0 when no run
 * failed, else 1.
 */
class RunCommand(private val environment: Environment, private val command: Command.Run) {
    fun execute(lines: (LineWriter) -> Unit): Int {
        val task = Catalogue.find(command.task) ?: throw Refusal("Unknown task ${command.task}; scripts\\eval.ps1 list shows the tasks.")
        // The task that the runs run: live, the task; without a model, its stand-in when it has one. Its needs decide the AVD.
        val executed = if (command.live) task else task.dryRun?.standIn?.let { Catalogue.find(it) } ?: task
        val session = Session(environment, command.device, Session.needs(command.live, listOf(executed)))
        val writer = LineWriter(session.console, command.results?.let { ResultsFile(Paths.get(it), environment.clock) })
        lines(writer)
        val dryRun = task.dryRun
        if (!command.live && dryRun == null) {
            writer.writeOnce(task.name, 1, RunLine(task.name, 1, RunResult.SKIPPED, null, CheckResult.SKIPPED, Reason.UNTESTABLE), RunDetail.empty(task.name, 1))
            session.console.line("Task ${task.name} has no form without a model, so it runs only with --live.")
            return 0
        }
        if (command.live && !task.runsLive) {
            writer.writeOnce(task.name, 1, RunLine(task.name, 1, RunResult.SKIPPED, null, CheckResult.SKIPPED, Reason.UNTESTABLE), RunDetail.empty(task.name, 1))
            session.console.line("Task ${task.name} runs only with the scripted model, so it does not run with --live.")
            return 0
        }
        // Before the preflight, so that a task that this device does not run installs nothing and changes no setting.
        if (session.device.kind !in executed.devices) {
            writer.writeOnce(executed.name, 1, RunLine(executed.name, 1, RunResult.SKIPPED, null, CheckResult.SKIPPED, Reason.UNTESTABLE), RunDetail.empty(executed.name, 1))
            session.console.line("Task ${executed.name} does not run on ${session.device.kind.label}; scripts\\eval.ps1 list --device ${session.device.serial} shows the tasks that it runs.")
            return 0
        }
        // Every script that the runs install for the fixture: the first, then one for each restart.
        if (!command.live && session.device.kind == DeviceKind.A71 && dryRun?.phoneScript == null) {
            throw Refusal("This task has no A71 dry script.")
        }
        val scripts = if (command.live) emptyList() else dryRun!!.scriptsFor(command.customizations, session.device.kind)
        val runs = PlannedRuns.count(executed, if (command.dryRun) 1 else command.runs, session.console::warn)
        return session.guarded(live = command.live) {
            session.prepare(listOf(executed), command.live, scripts)
            val evaluation = session.evaluation(command.customizations, network = command.network)
            val options = RunOptions(command.live, command.model, command.name)
            // The error lines of a run that ended KESTREL_ERROR go next to the results file, or into eval-results without one.
            val results = command.results?.let { Paths.get(it).toAbsolutePath().parent } ?: environment.root.resolve("eval-results")
            val runner = session.runner(options, writer, evaluation, results)
            val failures = runner.runAll(executed, scripts.takeIf { !command.live }?.let(DryScripts::of), runs)
            evaluation.end(rounds = runner.reachedRounds)
            if (failures > 0) 1 else 0
        }
    }
}
