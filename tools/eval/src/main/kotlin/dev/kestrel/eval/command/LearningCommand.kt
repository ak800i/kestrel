package dev.kestrel.eval.command

import dev.kestrel.eval.device.DeviceKind
import dev.kestrel.eval.device.Refusal
import dev.kestrel.eval.report.ResultsFile
import dev.kestrel.eval.report.SuiteFolder
import dev.kestrel.eval.run.DryScripts
import dev.kestrel.eval.run.EvaluationSession
import dev.kestrel.eval.run.LineWriter
import dev.kestrel.eval.run.RunOptions
import dev.kestrel.eval.run.RunResult
import dev.kestrel.eval.task.LearningTasks
import java.time.format.DateTimeFormatter

/**
 * `learning --device <serial>` (main spec 18.8's row of 8E and 22.5.7; plan 8E): a route's second verified proposal, its
 * suggestion and its acceptance on kestrel-api37, with the scripted model, in an evaluation session of its own that learns
 * by its debug-only switch (`customization-eval do=open --ez learning true`; spec 22.8.3's amendment), so that no other
 * task's round runs in a session that learns and the owner's context never learns from a test. Its results go into
 * `eval-results\<device>-learning-<stamp>\` (`runs.txt` and `details.txt`). Returns 0 when the run passed, else 1.
 */
class LearningCommand(private val environment: Environment, private val command: Command.Learning) {
    fun execute(lines: (LineWriter) -> Unit): Int {
        val session = Session(environment, command.device)
        if (session.device.kind != DeviceKind.EMULATOR) throw Refusal("The route's suggestion runs on kestrel-api37 only.")
        val folder = environment.root.resolve("eval-results").resolve("${session.device.kind.folder}-learning-${environment.clock.now().format(STAMP)}")
        val writer = LineWriter(
            session.console,
            ResultsFile(folder.resolve(SuiteFolder.RUNS), environment.clock),
            ResultsFile(folder.resolve(SuiteFolder.DETAILS), environment.clock),
        )
        lines(writer)
        val task = LearningTasks.ROUTE_SUGGESTION
        val scripts = task.dryRun!!.scriptsFor(EvaluationSession.NONE)
        return session.guarded {
            session.prepare(listOf(task), live = false, scripts = scripts)
            val evaluation = session.evaluation(EvaluationSession.NONE, learning = true)
            val failures = session.runner(RunOptions(live = false), writer, evaluation).runAll(task, DryScripts.of(scripts), runs = 1)
            evaluation.end(rounds = writer.lines.last().result != RunResult.SKIPPED)
            session.console.line("The results are in $folder.")
            if (failures > 0) 1 else 0
        }
    }

    private companion object {
        val STAMP: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss")
    }
}
