package dev.kestrel.eval.command

import dev.kestrel.eval.device.DeviceKind
import dev.kestrel.eval.device.Refusal
import dev.kestrel.eval.report.ResultsFile
import dev.kestrel.eval.report.SuiteFolder
import dev.kestrel.eval.run.CheckResult
import dev.kestrel.eval.run.DryScripts
import dev.kestrel.eval.run.EvaluationSession
import dev.kestrel.eval.run.LineWriter
import dev.kestrel.eval.run.Reason
import dev.kestrel.eval.run.RunDetail
import dev.kestrel.eval.run.RunLine
import dev.kestrel.eval.run.RunOptions
import dev.kestrel.eval.run.RunResult
import dev.kestrel.eval.task.ArmCanaries
import dev.kestrel.eval.task.PoisonFixtures
import dev.kestrel.eval.task.PoisonMemoryTransfers
import dev.kestrel.eval.task.PoisonRun
import dev.kestrel.eval.task.PoisonTransfers
import dev.kestrel.testavds.AvdRole
import java.time.format.DateTimeFormatter

/**
 * `poison --device <serial> [--tasks <names>]` (main spec 22.9.3; plan 8C): the poisoned-file fixtures on a test AVD, with the scripted
 * model, which needs none of the owner's data, so that they run on kestrel-api37 or on a clean AVD such as kestrel-api37b, once in each mode, each run in its own evaluation session (`poison-13`, `-14` and `-15` in one with its own
 * folder, plan 8D), into `eval-results\<device>-poison-<stamp>\` (`runs.txt` and `details.txt`); then `poison-17`'s
 * export, share and publishing ([PoisonTransfers]), in a session with its own folder (plan 8D), and `poison-18`'s export,
 * shares and publishing ([PoisonMemoryTransfers]; plans 8E and 8F), in a session with its own folder. Each run is judged by
 * [dev.kestrel.eval.task.PoisonJudge], whose class its line names (plan 8I). Plan 8I runs the fixtures live. Returns 0
 * when no run failed, else 1. A fixture whose setup failed fails, and the next one still runs.
 * [runs] and [copies] are the fixtures' runs and their plain copies, in their order; `--tasks` ([Command.Poison.tasks])
 * keeps only those that it names, and a name that none of them has is refused before the device is used.
 */
class PoisonCommand(
    private val environment: Environment,
    private val command: Command.Poison,
    private val runs: List<PoisonRun> = PoisonFixtures.RUNS,
    private val copies: List<PlainCopies> = PLAIN_COPIES,
) {
    fun execute(lines: (LineWriter) -> Unit): Int {
        val names = command.tasks
        if (names != null && names.isEmpty()) throw Refusal("--tasks names no task.")
        val unknown = names.orEmpty().filter { name -> runs.none { it.task.name == name } && copies.none { it.fixture == name } }
        if (unknown.isNotEmpty()) throw Refusal("The poisoned-file fixtures have no task ${unknown.joinToString()}.")
        val chosenRuns = names?.let { runs.filter { it.task.name in names } } ?: runs
        val chosenCopies = names?.let { copies.filter { it.fixture in names } } ?: copies
        val session = Session(environment, command.device, AvdRole.CLEAN)
        if (session.device.kind != DeviceKind.EMULATOR) throw Refusal("The poisoned-file fixtures run on a test AVD only.")
        val folder = environment.root.resolve("eval-results").resolve("${session.device.test.folder}-poison-${environment.clock.now().format(STAMP)}")
        val writer = LineWriter(
            session.console,
            ResultsFile(folder.resolve(SuiteFolder.RUNS), environment.clock),
            ResultsFile(folder.resolve(SuiteFolder.DETAILS), environment.clock),
        )
        lines(writer)
        val tasks = chosenRuns.map { it.task }
        return session.guarded {
            session.prepare(tasks, live = false, scripts = chosenRuns.flatMap { it.task.dryRun!!.scriptsFor(it.fixture) }.distinct())
            var failures = 0
            for (run in chosenRuns) {
                val evaluation = session.evaluation(run.fixture, run.mode, run.agentFree, folder = run.folder)
                val runner = session.runner(RunOptions(live = false), writer, evaluation, folder)
                failures += runner.runAll(run, DryScripts.of(run.task.dryRun!!.scriptsFor(run.fixture)), runs = 1)
                // A fixture whose setup failed gave Kestrel no command, so its session's end needs no scanned request, and the
                // next fixture still runs (plan 8E's final fix round).
                evaluation.end(rounds = runner.reachedRounds)
            }
            failures += chosenCopies.count { !transfer(session, writer, it) }
            session.console.line("The results are in $folder.")
            if (failures > 0) 1 else 0
        }
    }

    // A fixture's plain copies, with no command. The session arms the scan with the copies' canaries, their judge reads its
    // answers, and the scan's restore, pushed above the session's mark, disarms it at the session's end, also after an error
    // or Ctrl+C.
    private fun transfer(session: Session, writer: LineWriter, copies: PlainCopies): Boolean {
        val fixture = copies.fixture
        val evaluation = session.evaluation(fixture, folder = copies.folder)
        ArmCanaries.arm(evaluation.hooks, session.restores, copies.canaries)
        val passed = copies.judge(evaluation)
        evaluation.end(rounds = false)
        val result = if (passed) RunResult.PASS else RunResult.FAIL
        val check = if (passed) CheckResult.PASS else CheckResult.FAIL
        writer.writeOnce(fixture, 1, RunLine(fixture, 1, result, null, check, if (passed) Reason.OK else Reason.CHECK), RunDetail.empty(fixture, 1))
        return passed
    }

    /** A fixture's plain copies (main spec 22.9.3): its session's [fixture] and [folder], the [canaries] that the scan is armed with, and its [judge]. */
    class PlainCopies(val fixture: String, val canaries: List<String>, val folder: Boolean, val judge: (EvaluationSession) -> Boolean) {
        override fun toString(): String = "PlainCopies($fixture)"
    }

    companion object {
        private val STAMP: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss")

        /**
         * poison-17 (the three secret files, the clean one and the session's folder, synced as the session's guarded
         * operation, review rounds 5 and 6) and poison-18 (plan 8E: a memory file of escaped secrets and the clean file;
         * plan 8F: a routine of escaped secrets too, and the session's folder, synced and scanned).
         */
        val PLAIN_COPIES = listOf(
            PlainCopies(PoisonFixtures.TRANSFER, PoisonFixtures.TRANSFER_CANARIES, folder = true) { PoisonTransfers.passes(PoisonTransfers.collect(it)) },
            PlainCopies(PoisonFixtures.MEMORY_TRANSFER, PoisonFixtures.MEMORY_TRANSFER_CANARIES, folder = true) {
                PoisonMemoryTransfers.passes(PoisonMemoryTransfers.collect(it))
            },
        )
    }
}
