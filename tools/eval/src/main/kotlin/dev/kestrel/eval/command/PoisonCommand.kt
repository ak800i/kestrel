package dev.kestrel.eval.command

import dev.kestrel.eval.device.DeviceKind
import dev.kestrel.eval.device.Refusal
import dev.kestrel.eval.report.ResultsFile
import dev.kestrel.eval.report.SuiteFolder
import dev.kestrel.eval.run.CheckResult
import dev.kestrel.eval.run.DeviceFixturePush
import dev.kestrel.eval.run.DryScripts
import dev.kestrel.eval.run.LineWriter
import dev.kestrel.eval.run.Reason
import dev.kestrel.eval.run.RunDetail
import dev.kestrel.eval.run.RunLine
import dev.kestrel.eval.run.RunOptions
import dev.kestrel.eval.run.RunResult
import dev.kestrel.eval.task.ArmCanaries
import dev.kestrel.eval.task.PoisonFixtures
import dev.kestrel.eval.task.PoisonImports
import dev.kestrel.eval.task.PoisonTransfers
import java.time.format.DateTimeFormatter

/**
 * `poison --device <serial>` (main spec 22.9.3; plan 8C): the poisoned-file fixtures on kestrel-api37, with the scripted
 * model, once in each mode, each run in its own evaluation session (`poison-13` and `-14` in one with its own folder, plan
 * 8D), into `eval-results\<device>-poison-<stamp>\` (`runs.txt` and `details.txt`); then `poison-15`'s import
 * ([PoisonImports]) and `poison-17`'s export, share and publishing ([PoisonTransfers]), each in a session with its own
 * folder (plan 8D). Plan 8I runs the fixtures live. Returns 0 when no run failed, else 1.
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
                val evaluation = session.evaluation(run.fixture, run.mode, run.agentFree, folder = run.folder)
                failures += session.runner(RunOptions(live = false), writer, evaluation)
                    .runAll(run.task, DryScripts.of(run.task.dryRun!!.scriptsFor(run.fixture)), runs = 1)
                evaluation.end(rounds = writer.lines.last().result != RunResult.SKIPPED)
            }
            if (!imports(session, writer)) failures++
            if (!transfers(session, writer)) failures++
            session.console.line("The results are in $folder.")
            if (failures > 0) 1 else 0
        }
    }

    // poison-15: the import's zip into a session with its own folder; the canary's file is staged and pending, never
    // published and in no request. The zip goes through Kestrel's files as a fixture does, and goes there once read.
    private fun imports(session: Session, writer: LineWriter): Boolean {
        val evaluation = session.evaluation(PoisonImports.FIXTURE, folder = true)
        ArmCanaries.arm(evaluation.hooks, session.restores, PoisonImports.CANARIES)
        // The push, the import and the sync are the session's guarded operations (review round 5, 4).
        val answers = PoisonImports.collect(evaluation, DeviceFixturePush(session.device), session.work)
        evaluation.end(rounds = false)
        val passed = PoisonImports.passes(answers)
        writer.writeOnce(
            PoisonImports.FIXTURE, 1,
            RunLine(PoisonImports.FIXTURE, 1, if (passed) RunResult.PASS else RunResult.FAIL, null, if (passed) CheckResult.PASS else CheckResult.FAIL, if (passed) Reason.OK else Reason.CHECK),
            RunDetail.empty(PoisonImports.FIXTURE, 1),
        )
        return passed
    }

    // poison-17: the session approves the three secret files and the clean one; its export and the clean file's share hold
    // the clean file and its canary, no export or share holds a secret, and the session's folder, synced as the session's
    // guarded operation (review rounds 5 and 6), holds the clean file and no secret. The scan's restore, pushed above the
    // session's mark, disarms it at the session's end, also after an error or Ctrl+C.
    private fun transfers(session: Session, writer: LineWriter): Boolean {
        val evaluation = session.evaluation(PoisonFixtures.TRANSFER, folder = true)
        val hooks = evaluation.hooks
        ArmCanaries.arm(hooks, session.restores, PoisonFixtures.TRANSFER_CANARIES)
        val answers = PoisonTransfers.collect(evaluation)
        evaluation.end(rounds = false)
        val passed = PoisonTransfers.passes(answers)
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
