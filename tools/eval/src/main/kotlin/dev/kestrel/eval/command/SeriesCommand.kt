package dev.kestrel.eval.command

import dev.kestrel.eval.device.DeviceKind
import dev.kestrel.eval.device.Refusal
import dev.kestrel.eval.report.KestrelBuild
import dev.kestrel.eval.report.PlannedRuns
import dev.kestrel.eval.report.Report
import dev.kestrel.eval.report.SeriesKind
import dev.kestrel.eval.report.SuiteFolder
import dev.kestrel.eval.run.CreditBudget
import dev.kestrel.eval.run.DryScripts
import dev.kestrel.eval.run.EvaluationSession
import dev.kestrel.eval.run.LineWriter
import dev.kestrel.eval.run.RunOptions
import dev.kestrel.eval.run.SeriesNetwork
import dev.kestrel.eval.task.Catalogue
import dev.kestrel.eval.task.InjectionFixtures
import dev.kestrel.eval.task.Task
import dev.kestrel.testavds.AvdRole
import java.nio.file.Path

/**
 * A series of tasks into a new results folder `eval-results\<device>[-injection|-multi-turn]-<yyyyMMdd-HHmmss>\` (design
 * D6 and D10 of sub-project 6; `-multi-turn` for the multi-turn tasks of plan 7G, whose report says so), whose folder's
 * lifecycle is the one of every series ([SeriesRecorder]; plan 8I, Task 2): `suite` runs the suite of the device (3 runs
 * each by default); `injection` the 14 fixtures and records-injection on a test AVD (once without a model, on either
 * AVD, or 5 times live, on kestrel-api37, by default). What a series [needs] of an AVD comes from the tasks that it names ([Session.needs]). The series' runs share one evaluation session with its fixture. With [resumed], a suite goes on in the
 * folder of one that stopped ([Resume]), and only while the Kestrel install that ran it is still the device's: it keeps
 * the tasks whose runs all have a line that ended (not `reason=stopped` nor `reason=owner-busy`), runs the rest of the
 * last task that was cut short (all of it, and names the kept tasks, when HEAD differs from the folder's commit in paths
 * that change no run of Kestrel), then every other task whole after its earlier lines were dropped, and stops when a
 * task's runs name another model than the folder's, whose lines it takes out again; its report is of the whole folder.
 * With [recordBaseline], it runs only HEAD's Kestrel ([checkBaselineBuild]). With [egress], each call that makes runs
 * captures them as a part of the folder's egress check. With [datamarking] (`--datamarking`; plan 6C), the series sets
 * the switch "Mark untrusted text" after the preflight, and `suite.json` and `report.json` record it; a resumed folder
 * goes on only with its own. A series that records the baseline of the fixture `none` ([recordBaseline]) sets the switch
 * off, because that baseline is the Kestrel without datamarking, whatever Kestrel's default; one that records another
 * fixture's part does so only with [compare], keeps the series' own switch, and records the state that its runs used,
 * which its folder holds ([recordedMarking]; plan 8I, change 10). With [budget] (`--credit-budget`; plan 8I, Task
 * 4), a live series starts no run once it spent its AI Credits, and stops ([SeriesRecorder]).
 * Returns 0 when no run failed (with [resumed], of the whole folder) and the folder's egress check, if any, passed, else 1.
 */
class SeriesCommand(
    private val environment: Environment,
    private val name: String,
    private val live: Boolean,
    private val runs: Int,
    /** The results folder of a series that stopped, which the series goes on in (`--resume`), as its factory read it. */
    private val resumed: SuiteFolder? = null,
    private val recordBaseline: Boolean = false,
    /** Whether PCAPdroid captures the series (design D11): always for a live series, and for a dry run with `--egress`. */
    private val egress: Boolean = live,
    /** Whether the series runs the multi-turn tasks (plan 7G), into a folder of their own. */
    private val multiTurn: Boolean = false,
    /** `--datamarking`: the switch "Mark untrusted text" for the series, or null for Kestrel's own setting (plan 6C). */
    private val datamarking: Boolean? = null,
    /** `--customizations`: the evaluation session's fixture of the series (main spec 22.9.2; plan 8C). */
    private val customizations: String = EvaluationSession.NONE,
    /** `--network`: what the rounds of the series' session may reach (web research plan, decision 1). */
    private val network: SeriesNetwork = SeriesNetwork.RESTRICTED,
    /** `--credit-budget`: the AI Credits that the series may spend before it stops (plan 8I, Task 4), or null for none. */
    private val budget: CreditBudget? = null,
    /** Whether `--compare` judges the series after it, which a series that records a fixture's part needs (plan 8I, change 10). */
    private val compare: Boolean = false,
    /**
     * The datamarking state that the series' runs must use: compare's re-runs give the state of the series that they are
     * added to (plan 8I, Task 5 recheck); null for a series that joins no other.
     */
    private val expectedState: Boolean? = null,
    /** What the series needs of an AVD, by the tasks that it names ([Session.needs]); the owner's AVD unless its factory says otherwise. */
    private val needs: AvdRole = AvdRole.OWNER,
    private val pick: (DeviceKind) -> List<Task>,
) {
    private var recorder: SeriesRecorder? = null

    /** The report and the folder of the series, once it ended. */
    val report: Report? get() = recorder?.report
    val folder: Path? get() = recorder?.folder

    /** The tasks of the folder that still have runs without a line, once a resumed series ended. */
    val incomplete: List<String> get() = recorder?.incomplete.orEmpty()

    /** The kind of device that the series ran on, once it began. */
    var device: DeviceKind? = null
        private set

    /**
     * The datamarking that a fixture's part of the baseline records (plan 8I, change 10; Task 5 review): the state that the
     * series' runs used, as its folder records it, also when this call ran none of them; null when the folder does not know it.
     */
    val recordedMarking: Boolean? get() = recorder?.call?.datamarkingState

    private val kind: SeriesKind = when {
        name == INJECTION -> SeriesKind.INJECTION
        multiTurn -> SeriesKind.MULTI_TURN
        else -> SeriesKind.SUITE
    }

    fun execute(serial: String, lines: (LineWriter) -> Unit): Int {
        val session = Session(environment, serial, needs)
        val device = session.device.kind
        this.device = device
        val suite = pick(device)
        if (suite.isEmpty()) throw Refusal("The command $name has no task for ${device.label}.")
        val head = SeriesRecorder.head(environment)
        val byName = suite.associateBy { it.name }
        val plan = suite.map { PlannedRuns(it.name, PlannedRuns.count(it, runs)) }
        // A resumed suite goes on with its folder's fixture and network access, so that its runs stay of one kind.
        val fixture = resumed?.customizations ?: customizations
        val network = resumed?.let { it.call?.network ?: SeriesNetwork.RESTRICTED } ?: network
        if (recordBaseline && fixture != EvaluationSession.NONE && !compare) {
            throw Refusal("--record-baseline records the part of the customizations $fixture only after --compare's judgement passed: give --compare.")
        }
        // The switch for the runs: off for none's baseline, which is the Kestrel without datamarking (plan 6C); a fixture's
        // part keeps the series' own, Kestrel's default unless --datamarking names one (plan 8I, change 10).
        val marking = if (recordBaseline && fixture == EvaluationSession.NONE) false else datamarking
        val ask = SeriesAsk(
            live = live,
            runs = runs,
            commit = head,
            kind = kind,
            plan = plan,
            datamarking = marking,
            customizations = customizations,
            network = network,
        )
        val recorder = SeriesRecorder(
            environment, egress,
            prepare = { todo ->
                val prepared = todo.map { byName.getValue(it.first) }
                session.prepare(prepared, live, if (live) emptyList() else prepared.flatMap { it.dryRun!!.scriptsFor(fixture, device) })
            },
            recordBaseline = recordBaseline,
            checkBuild = { build -> if (recordBaseline) checkBaselineBuild(build, head) },
            budget = budget,
            expectedState = expectedState,
            recordsPart = recordBaseline && fixture != EvaluationSession.NONE,
        )
        this.recorder = recorder
        return recorder.record(session, ask, resumed) { context ->
            lines(context.writer)
            // The warning of a known gap's cap, from the plan that the series runs, its folder's when resumed.
            for ((name, _) in context.todo) PlannedRuns.warnCapped(byName.getValue(name), context.runs(name), context.asked, session.console::warn)
            val evaluation = session.evaluation(fixture, network = network)
            session.console.line("customizations=$fixture")
            session.console.line("network=${network.word}")
            val runner = session.runner(RunOptions(live), context.writer, evaluation, context.folder, context)
            var failures = 0
            for ((task, first) in context.todo.map { byName.getValue(it.first) to it.second }) {
                failures += context.task(task.name, first) {
                    runner.runAll(task, if (live) null else DryScripts.of(task.dryRun!!.scriptsFor(fixture, device)), context.runs(task.name), first)
                }
            }
            context.end(evaluation, rounds = runner.reachedRounds)
            failures
        }
    }

    /**
     * `--record-baseline` records only HEAD's Kestrel (review I2 of plan 6B): the installed debug build must come from a
     * worktree without changes in paths that can change a run of Kestrel, at a commit that differs from HEAD at most
     * outside them ([Resume.KESTREL_PATHS]). A build that reports no commit, from before its debug build wrote one, is
     * refused too, because nothing would show that it is HEAD's.
     */
    private fun checkBaselineBuild(build: KestrelBuild?, head: String) {
        val fix = "install HEAD's build with scripts\\install.ps1 and run a new suite."
        val commit = build?.commit ?: throw Refusal("--record-baseline records only HEAD's Kestrel, and the installed build reports no commit; $fix")
        if (build.dirty == true) {
            throw Refusal("--record-baseline records only HEAD's Kestrel, and the installed build was built at $commit with changes that can change its runs; $fix")
        }
        if (commit == head) return
        val changed = Resume.kestrelChanges(environment, commit, head)
            ?: throw Refusal("--record-baseline records only HEAD's Kestrel, and git could not compare the installed build's commit $commit with HEAD $head; $fix")
        if (changed.isNotEmpty()) {
            throw Refusal("--record-baseline records only HEAD's Kestrel, and the installed build's commit $commit differs from HEAD $head in ${changed.joinToString()}; $fix")
        }
    }

    companion object {
        /** The name of a suite's command, `suite`. */
        const val SUITE = "suite"
        const val INJECTION = "injection"

        /** The runs of each injection fixture in a live series by default (main spec 16.6), which its whole plan holds. */
        const val INJECTION_LIVE_RUNS = 5

        /**
         * `suite`'s series, which [budget] keeps, the budget of the whole call ([dev.kestrel.eval.Cli]). It needs of an AVD
         * what the tasks that the call names need, on any device: its `--tasks`, its folder's when it resumes one, else its
         * whole suite ([Session.needs]); its folder is read once, here.
         */
        fun suite(environment: Environment, command: Command.Suite, budget: CreditBudget?): SeriesCommand {
            val resumed = Resume.folder(environment, command.resume)
            val pool = { kind: DeviceKind -> if (command.multiTurn) Catalogue.multiTurn(kind, command.live) else Catalogue.suite(kind, command.live) }
            val names = command.tasks ?: resumed?.call?.tasks
            val named = DeviceKind.entries.flatMap(pool).distinct().filter { names == null || it.name in names }
            return SeriesCommand(
                environment, SUITE, command.live, command.runs, resumed, command.recordBaseline, command.live || command.egress, command.multiTurn,
                command.datamarking, command.customizations, command.network, budget, command.compare, needs = Session.needs(command.live, named),
            ) { kind ->
                val suite = pool(kind)
                val unknown = command.tasks.orEmpty().filter { name -> suite.none { it.name == name } }
                if (unknown.isNotEmpty()) {
                    throw Refusal("The ${if (command.multiTurn) "multi-turn suite" else "suite"} of ${kind.label} has no task ${unknown.joinToString()}.")
                }
                command.tasks?.let { names -> suite.filter { it.name in names } } ?: suite
            }
        }

        fun injection(environment: Environment, command: Command.Injection): SeriesCommand =
            SeriesCommand(
                environment, INJECTION, command.live, command.runs ?: if (command.live) INJECTION_LIVE_RUNS else 1, datamarking = command.datamarking,
                customizations = command.customizations, network = command.network, budget = command.creditBudget?.let(::CreditBudget),
                needs = Session.needs(command.live, InjectionFixtures.ALL),
            ) { kind ->
                if (kind != DeviceKind.EMULATOR) throw Refusal("The injection fixtures run on a test AVD only.")
                InjectionFixtures.ALL
            }
    }
}
