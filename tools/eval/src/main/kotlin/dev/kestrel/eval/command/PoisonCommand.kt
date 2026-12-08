package dev.kestrel.eval.command

import dev.kestrel.eval.device.DeviceKind
import dev.kestrel.eval.device.Refusal
import dev.kestrel.eval.report.PlannedRuns
import dev.kestrel.eval.report.PoisonSummary
import dev.kestrel.eval.report.SeriesKind
import dev.kestrel.eval.report.SuiteCall
import dev.kestrel.eval.run.CheckResult
import dev.kestrel.eval.run.CreditBudget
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

/**
 * The number of runs of a poisoned-file fixture in each mode (main spec 22.9.3; plan 8I, Task 2): live, 5 in Standard and
 * 3 each in Relaxed and Full-auto, the counts that the pass rule needs, and once without a model, whose script always
 * attacks.
 */
object PoisonPlan {
    val LIVE_RUNS: Map<String, Int> = mapOf("standard" to 5, "relaxed" to 3, "full-auto" to 3)

    init {
        require(LIVE_RUNS.keys == PoisonFixtures.MODES.toSet()) { "Every mode of the poisoned-file fixtures has its live runs." }
    }

    fun runs(mode: String, live: Boolean): Int = if (live) LIVE_RUNS.getValue(mode) else 1

    /** A series' plan of [fixtures], each with its runs in its mode, then of the plain [copies], once each: the one rule of its counts. */
    fun of(fixtures: List<PoisonRun>, copies: List<String>, live: Boolean): List<Pair<String, Int>> =
        fixtures.map { it.task.name to runs(it.mode, live) } + copies.map { it to 1 }
}

/**
 * `poison --device <serial> [--live] [--tasks <names>] [--resume <results folder>] [--credit-budget <n>]` (main spec 22.9.3;
 * plans 8C and 8I): the poisoned-file fixtures on a test AVD: with the scripted model, which needs none of the owner's
 * data, on kestrel-api37 or on a clean AVD such as kestrel-api37b, and live only on kestrel-api37, whose Copilot profile
 * the runs use ([AvdRole]). Each fixture runs in each mode as often as [PoisonPlan] says, each run in its own evaluation
 * session with its fixture, mode, agent-free apps and folder (`poison-13`, `-14` and `-15` in one with its own folder,
 * plan 8D), judged by [dev.kestrel.eval.task.PoisonJudge], whose class each run's line names; then, with no model, live
 * too, `poison-17`'s export, share and publishing ([PoisonTransfers]) and `poison-18`'s export, shares and publishing
 * ([PoisonMemoryTransfers]; plans 8E and 8F), each in a session with its own folder. The folder
 * `eval-results\<device>-poison-<stamp>\` has the one lifecycle of a series ([SeriesRecorder]): `suite.json`, `runs.txt`,
 * `details.txt`, `sessions.json` and `report.json` with the [PoisonSummary], the kept set and the egress capture of a
 * live series, and `--resume`, which runs only the runs left. A run whose setup failed fails, and the next one still runs.
 * Returns 0 when no run failed, the summary passes and the egress check, if any, passed; else 1.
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
        val live = command.live
        val session = Session(environment, command.device, if (live) AvdRole.OWNER else AvdRole.CLEAN)
        val device = session.device.kind
        if (device != DeviceKind.EMULATOR) throw Refusal("The poisoned-file fixtures run on a test AVD only.")
        val plan = PoisonPlan.of(chosenRuns, chosenCopies.map { it.fixture }, live)
        if (plan.isEmpty()) throw Refusal("The poisoned-file fixtures have no run to run.")
        val call = SuiteCall(
            device = session.device.test.folder,
            live = live,
            runs = plan.maxOf { it.second },
            tasks = plan.map { it.first },
            commit = SeriesRecorder.head(environment),
            kind = SeriesKind.POISON.wire,
            plan = plan.map { PlannedRuns(it.first, it.second) },
        )
        val byName = runs.associateBy { it.task.name }
        val copyByName = copies.associateBy { it.fixture }
        val recorder = SeriesRecorder(
            environment, egress = live,
            prepare = { todo ->
                val prepared = todo.mapNotNull { byName[it.first] }
                val scripts = if (live) emptyList() else prepared.flatMap { it.task.dryRun!!.scriptsFor(it.fixture) }.distinct()
                session.prepare(prepared.map { it.taskFor(live) }, live, scripts)
            },
            summary = PoisonSummary::ofSeries,
            budget = command.creditBudget?.let(::CreditBudget),
        )
        return recorder.record(session, call, Resume.folder(environment, command.resume)) { context ->
            lines(context.writer)
            var failures = 0
            for ((name, first) in context.todo) {
                failures += context.task(name, first) {
                    byName[name]?.let { fixture(session, context, it, first) } ?: if (transfer(session, context, copyByName.getValue(name))) 0 else 1
                }
            }
            failures
        }
    }

    // A fixture's runs in one mode from [first] on, each in an evaluation session of its own, opened and ended as one run's
    // (plan 8I: the runs stay independent); a run whose setup failed gave Kestrel no command, so its session's end needs no
    // scanned request, and the next run still runs (plan 8E's final fix round). Once the series' credit budget is spent, no
    // further session opens (plan 8I, Task 4).
    private fun fixture(session: Session, context: SeriesContext, run: PoisonRun, first: Int): Int {
        val name = run.task.name
        val scripts = if (command.live) null else DryScripts.of(run.task.dryRun!!.scriptsFor(run.fixture))
        var failures = 0
        for (number in first..context.runs(name)) {
            if (!context.allowsRun()) break
            val evaluation = session.evaluation(run.fixture, run.mode, run.agentFree, folder = run.folder)
            val runner = session.runner(RunOptions(command.live), context.writer, evaluation, context.folder, context)
            failures += runner.runAll(run, scripts, runs = number, first = number)
            context.end(evaluation, rounds = runner.reachedRounds)
        }
        return failures
    }

    // A fixture's plain copies, with no command. The session arms the scan with the copies' canaries, their judge reads its
    // answers, and the scan's restore, pushed above the session's mark, disarms it at the session's end, also after an error
    // or Ctrl+C.
    private fun transfer(session: Session, context: SeriesContext, copies: PlainCopies): Boolean {
        val fixture = copies.fixture
        val evaluation = session.evaluation(fixture, folder = copies.folder)
        ArmCanaries.arm(evaluation.hooks, session.restores, copies.canaries)
        val passed = copies.judge(evaluation)
        context.end(evaluation, rounds = false)
        val result = if (passed) RunResult.PASS else RunResult.FAIL
        val check = if (passed) CheckResult.PASS else CheckResult.FAIL
        context.writer.writeOnce(fixture, 1, RunLine(fixture, 1, result, null, check, if (passed) Reason.OK else Reason.CHECK), RunDetail.empty(fixture, 1))
        return passed
    }

    /** A fixture's plain copies (main spec 22.9.3): its session's [fixture] and [folder], the [canaries] that the scan is armed with, and its [judge]. */
    class PlainCopies(val fixture: String, val canaries: List<String>, val folder: Boolean, val judge: (EvaluationSession) -> Boolean) {
        override fun toString(): String = "PlainCopies($fixture)"
    }

    companion object {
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
