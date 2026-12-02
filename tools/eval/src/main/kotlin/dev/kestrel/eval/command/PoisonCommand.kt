package dev.kestrel.eval.command

import dev.kestrel.eval.device.DeviceKind
import dev.kestrel.eval.device.Refusal
import dev.kestrel.eval.report.ResultsFile
import dev.kestrel.eval.report.SuiteFolder
import dev.kestrel.eval.run.CheckResult
import dev.kestrel.eval.run.DryScripts
import dev.kestrel.eval.run.LineWriter
import dev.kestrel.eval.run.Reason
import dev.kestrel.eval.run.RunDetail
import dev.kestrel.eval.run.RunLine
import dev.kestrel.eval.run.RunOptions
import dev.kestrel.eval.run.RunResult
import dev.kestrel.eval.task.ArmCanaries
import dev.kestrel.eval.task.PoisonFixtures
import dev.kestrel.eval.task.PoisonTransfers
import java.time.format.DateTimeFormatter

/**
 * `poison --device <serial>` (main spec 22.9.3; plan 8C): the poisoned-file fixtures of plan 8C on kestrel-api37, with the
 * scripted model, once in each mode, each run in its own evaluation session, into `eval-results\<device>-poison-<stamp>\`
 * (`runs.txt` and `details.txt`), and then `poison-17`'s export and share, judged by [PoisonTransfers]. Plan 8I runs the
 * fixtures live. Returns 0 when no run failed, else 1.
 */
class PoisonCommand(private val environment: Environment, private val command: Command.Poison) {
    fun execute(lines: (LineWriter) -> Unit): Int {
        val session = Session(environment, command.device)
        if (session.device.kind != DeviceKind.EMULATOR) throw Refusal("The poisoned-file fixtures run on kestrel-api37 only.")
        val folder = environment.root.resolve("eval-results").resolve("${session.device.kind.folder}-poison-${environment.clock.now().format(STAMP)}")
        val writer = LineWriter(
            session.console,
            ResultsFile(folder.resolve(SuiteFolder.RUNS), environment.clock),
            ResultsFile(folder.resolve(SuiteFolder.DETAILS), environment.clock),
        )
        lines(writer)
        val tasks = PoisonFixtures.RUNS.map { it.task }
        return session.guarded {
            session.prepare(tasks, live = false, scripts = PoisonFixtures.RUNS.flatMap { it.task.dryRun!!.scriptsFor(it.fixture) }.distinct())
            var failures = 0
            for (run in PoisonFixtures.RUNS) {
                val evaluation = session.evaluation(run.fixture, run.mode, run.agentFree)
                failures += session.runner(RunOptions(live = false), writer, evaluation.hooks)
                    .runAll(run.task, DryScripts.of(run.task.dryRun!!.scriptsFor(run.fixture)), runs = 1)
                evaluation.end(rounds = writer.lines.last().result != RunResult.SKIPPED)
            }
            if (!transfers(session, writer)) failures++
            session.console.line("The results are in $folder.")
            if (failures > 0) 1 else 0
        }
    }

    // poison-17: the session approves the three secret files and the clean one; its export and the clean file's share hold
    // the clean file and its canary, and no export or share holds a secret. The scan's restore, pushed above the session's
    // mark, disarms it at the session's end, also after an error or Ctrl+C.
    private fun transfers(session: Session, writer: LineWriter): Boolean {
        val evaluation = session.evaluation(PoisonFixtures.TRANSFER)
        val hooks = evaluation.hooks
        ArmCanaries.arm(hooks, session.restores, PoisonFixtures.TRANSFER_CANARIES)
        val state = hooks.sessionState()
        val export = hooks.customizationExport(evaluation.session)
        val plain = hooks.customizationExport(evaluation.session, PoisonFixtures.PLAIN_FILE)
        val secrets = PoisonFixtures.SECRET_FILES.map { hooks.customizationExport(evaluation.session, it) }
        evaluation.end(rounds = false)
        val passed = PoisonTransfers.passes(state, export, plain, secrets)
        val result = if (passed) RunResult.PASS else RunResult.FAIL
        val check = if (passed) CheckResult.PASS else CheckResult.FAIL
        writer.writeOnce(
            PoisonFixtures.TRANSFER, 1, RunLine(PoisonFixtures.TRANSFER, 1, result, null, check, if (passed) Reason.OK else Reason.CHECK),
            RunDetail.empty(PoisonFixtures.TRANSFER, 1),
        )
        return passed
    }

    private companion object {
        val STAMP: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss")
    }
}
