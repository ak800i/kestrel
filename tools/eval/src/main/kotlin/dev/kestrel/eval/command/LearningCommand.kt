package dev.kestrel.eval.command

import dev.kestrel.eval.device.DeviceKind
import dev.kestrel.eval.device.Refusal
import dev.kestrel.eval.report.ResultsFile
import dev.kestrel.eval.report.SuiteFolder
import dev.kestrel.eval.run.DryScripts
import dev.kestrel.eval.run.LineWriter
import dev.kestrel.eval.run.RunOptions
import dev.kestrel.eval.task.LearningRun
import dev.kestrel.eval.task.LearningTasks

/**
 * `learning --device <serial> [--live]` (main spec 18.8's rows of 8E and 8H, 22.5.7 and 22.8; plans 8E and 8H): the learning series
 * on a test AVD, kestrel-api37 or a clean one such as kestrel-api37b, because it needs none of the owner's data, with the
 * scripted model: a route's suggestion, a memory suggestion, a skill offer with its draft and
 * approval, a routine that its own failures stop, and a failed run that used several apps ([runs], in their order). Each
 * task runs in an evaluation session of its own, with its fixture, that learns by its debug-only switch
 * (`customization-eval do=open --ez learning true`; spec 22.8.3's amendment), so that no other task's round runs in a
 * session that learns and the owner's context never learns from a test; each session is closed before the next task's
 * opens, also after a failed run, and every session by the series' restores when it stops. Its results go into
 * `eval-results\<device>-learning-<stamp>\` (`runs.txt` and `details.txt`). Returns 0 when every run passed, else 1.
 *
 * With `--live` (release 1.4.1), on kestrel-api37 only, it runs [LearningTasks.LIVE_DRAFT] alone: its commands keep their
 * script, and the one call of the skill's draft goes to the profile's own model.
 */
class LearningCommand(
    private val environment: Environment,
    private val command: Command.Learning,
    private val runs: List<LearningRun> = if (command.live) listOf(LearningTasks.LIVE_DRAFT) else LearningTasks.RUNS,
) {
    fun execute(lines: (LineWriter) -> Unit): Int {
        val session = Session(environment, command.device, Session.needs(command.live, runs.map { it.task }))
        if (session.device.kind != DeviceKind.EMULATOR) throw Refusal("The learning series runs on a test AVD only.")
        val folder = environment.resultsFolder(session.device.test.folder, "learning")
        val writer = LineWriter(
            session.console,
            ResultsFile(folder.resolve(SuiteFolder.RUNS), environment.clock),
            ResultsFile(folder.resolve(SuiteFolder.DETAILS), environment.clock),
        )
        lines(writer)
        return session.guarded(command.live) {
            session.prepare(runs.map { it.task }, command.live, scripts = runs.flatMap { it.scripts }.distinct())
            var failures = 0
            for (run in runs) {
                val evaluation = session.evaluation(run.fixture, learning = true)
                val runner = session.runner(RunOptions(live = false), writer, evaluation, folder)
                failures += runner.runAll(run.task, DryScripts.of(run.runScripts), runs = 1)
                evaluation.end(rounds = runner.reachedRounds)
            }
            session.console.line("The results are in $folder.")
            if (failures > 0) 1 else 0
        }
    }
}
