package dev.kestrel.eval.command

import dev.kestrel.eval.device.Refusal
import dev.kestrel.eval.egress.Capture
import dev.kestrel.eval.egress.EgressPart
import dev.kestrel.eval.egress.EgressParts
import dev.kestrel.eval.egress.PcapdroidKeys
import dev.kestrel.eval.report.KestrelBuild
import dev.kestrel.eval.report.PlannedRuns
import dev.kestrel.eval.report.PoisonSummary
import dev.kestrel.eval.report.Report
import dev.kestrel.eval.report.ResultsFile
import dev.kestrel.eval.report.SeriesKind
import dev.kestrel.eval.report.SuiteCall
import dev.kestrel.eval.report.SuiteFolder
import dev.kestrel.eval.run.BudgetReached
import dev.kestrel.eval.run.CreditBudget
import dev.kestrel.eval.run.Datamarking
import dev.kestrel.eval.run.EvalPermissions
import dev.kestrel.eval.run.EvaluationSession
import dev.kestrel.eval.run.LineWriter
import dev.kestrel.eval.run.RunDetail
import dev.kestrel.eval.run.RunLine
import dev.kestrel.eval.run.RunResult
import dev.kestrel.eval.run.SeriesGate
import dev.kestrel.eval.run.SeriesNetwork
import dev.kestrel.eval.run.SessionRecords
import dev.kestrel.eval.run.Stopping
import java.nio.file.Path
import kotlin.time.Duration.Companion.seconds

/**
 * What a series' command asks for (plan 8I on plan 8H): its call without the device, which [SeriesRecorder] adds from the
 * session's device ([on]), so that the folder's name, `suite.json`, `report.json`, the block lines and `--resume` take the
 * device from one source. The call's tasks are its [plan]'s run names, and its multi-turn flag is its [kind]'s.
 */
data class SeriesAsk(
    val live: Boolean,
    val runs: Int,
    val commit: String,
    val kind: SeriesKind,
    val plan: List<PlannedRuns>,
    val datamarking: Boolean? = null,
    val customizations: String = EvaluationSession.NONE,
    val network: SeriesNetwork = SeriesNetwork.RESTRICTED,
) {
    /** The call of this series on the [device] of that folder name ([dev.kestrel.eval.device.TestDevice.folder]). */
    fun on(device: String): SuiteCall = SuiteCall(
        device = device,
        live = live,
        runs = runs,
        tasks = plan.map { it.task },
        commit = commit,
        multiTurn = kind == SeriesKind.MULTI_TURN,
        datamarking = datamarking,
        customizations = customizations,
        network = network,
        kind = kind.wire,
        plan = plan,
    )
}

/**
 * What a series' command runs its runs with (plan 8I, Tasks 2 and 4): its results [folder], its [writer] of run and detail
 * lines, the runs left to run ([todo]: each name with its first run left, in the plan's order), the folder's [sessions],
 * the call's [stamp], the series' [plan], each name with its number of runs, which a resumed series reads from its folder,
 * the runs of each name that its call [asked] for (its folder's call's when resumed), which a known gap's planned runs may
 * be fewer than, and its credit [budget], which the series' [SeriesGate] keeps: once the budget is spent, no further run
 * starts ([allowsRun]), the task under way gets `reason=stopped` lines for its runs left, and no later task begins, so
 * that its runs have no line, as after Ctrl+C; `--resume` runs both.
 */
data class SeriesContext(
    val folder: Path,
    val writer: LineWriter,
    val todo: List<Pair<String, Int>>,
    val sessions: SessionRecords,
    val stamp: String,
    val plan: List<Pair<String, Int>>,
    val asked: Int,
    val budget: CreditBudget?,
    private val blocks: SeriesBlocks,
) : SeriesGate {
    /** The refusal of an evaluation session's end that stopped the series ([end]), which its report records. */
    var refusal: Refusal? = null
        private set

    /** Whether the series' credit budget kept a run from starting, which stops the series ([SeriesRecorder]). */
    @Volatile
    var stoppedByBudget: Boolean = false
        private set

    override fun allowsRun(): Boolean = (budget?.allowsNext() ?: true).also { allowed -> if (!allowed) stoppedByBudget = true }

    override val spent: Double? get() = budget?.spent

    /** The number of runs that the plan gives [name]. */
    fun runs(name: String): Int = plan.first { it.first == name }.second

    /**
     * Runs [name]'s runs from [first] on with [body], which returns how many of them failed: its block line comes first when
     * they begin with run 1, and in a resumed folder its runs' model must be the folder's. A task does not begin once the
     * series' budget is spent, and the runs of a task that the budget stopped on its way get `reason=stopped` for the runs
     * that did not start.
     */
    fun task(name: String, first: Int, body: () -> Int): Int {
        if (!allowsRun()) return 0
        return blocks.run(name, runs(name), first) {
            body().also {
                if (stoppedByBudget) (first..runs(name)).forEach { number -> writer.writeOnce(name, number, RunLine.stopped(name, number), RunDetail.empty(name, number)) }
            }
        }
    }

    /**
     * Ends [evaluation] after its runs, which reached Kestrel's rounds when [rounds], and appends its proofs to the folder's
     * `sessions.json`; a refusal of its end stops the series.
     */
    fun end(evaluation: EvaluationSession, rounds: Boolean) {
        val record = try {
            evaluation.end(rounds)
        } catch (e: Refusal) {
            refusal = e
            throw e
        }
        sessions.append(record)
    }

    override fun toString(): String = "SeriesContext(todo=${todo.size}, plan=${plan.size}, budget=$budget)"
}

/**
 * The blocks of a series' `runs.txt` (design D6 of sub-project 6): the block line `<name> on <device>, <n> runs` with the
 * series' [step] before a task's runs, which a71-agent.ps1's `Get-SittingRuns` and `--resume` read; in a [resumed] folder,
 * a task whose runs name another model than the folder's [model] has its lines taken out of runs.txt and details.txt
 * again, and stops the series.
 */
class SeriesBlocks internal constructor(
    private val runs: ResultsFile,
    private val details: ResultsFile,
    private val writer: LineWriter,
    private val device: String,
    private val step: String,
    private val resumed: Boolean,
    private var model: String?,
) {
    fun run(name: String, count: Int, first: Int, body: () -> Int): Int {
        val mark = SuiteFolder.lines(runs.path)
        val detailMark = SuiteFolder.lines(details.path)
        val before = writer.lines.size
        if (first == 1) runs.append(step, "$name on $device, $count runs")
        val failures = body()
        if (!resumed) return failures
        val named = writer.lines.drop(before).mapNotNull { it.answer?.get("model") }.filter { it != "none" }.toSet()
        val expected = model ?: named.firstOrNull()
        val other = named.firstOrNull { it != expected }
        if (other != null) {
            SuiteFolder.truncate(runs.path, mark)
            SuiteFolder.truncate(details.path, detailMark)
            throw Refusal(
                "The folder's runs used the model $expected, and this call's runs of $name used $other; their lines were taken out of " +
                    "runs.txt and details.txt again. Make $expected the default profile's model again, or run a new suite.",
            )
        }
        model = expected
        return failures
    }
}

/**
 * The one lifecycle of a series' results folder (plan 8I, Task 2; design D6, D10 and D11 of sub-project 6), which `suite`,
 * `injection` and `poison` share ([SeriesCommand], [PoisonCommand]): the folder `eval-results\<device>[-<word>]-<stamp>\`
 * ([Environment.resultsFolder], [dev.kestrel.eval.report.SeriesKind.folderWord]); `suite.json` ([SuiteCall]) with the
 * series' kind, plan and fixture, the datamarking state that its runs used (a resumed call under another state is
 * refused), the Kestrel
 * build, the kept set of a live series and the allowlist that its egress check judged by; the block line before each
 * task's runs in `runs.txt` and the detail lines in `details.txt` ([SeriesBlocks]); `--resume` ([Resume]), which goes on
 * only on the same install and runs only the runs left; the model check of a resumed folder; [EvalPermissions.grant]
 * before a live series; the egress capture of the call and its parts ([Capture], [EgressParts]); `sessions.json`
 * ([SessionRecords]); and `report.json`, with the poisoned-file [summary] and the refusal of a session's end. The command
 * owns its sessions and its runs: it gives its preflight of the runs left ([prepare]), checks the build of a baseline
 * ([checkBuild]), and runs the runs in [record]'s body.
 */
class SeriesRecorder(
    private val environment: Environment,
    /** Whether PCAPdroid captures the series (design D11): always for a live series, and for a dry run with `--egress`. */
    private val egress: Boolean,
    /** The command's preflight of the runs left, each name with its first run, before the device changes for the series. */
    private val prepare: (List<Pair<String, Int>>) -> Unit,
    /** Whether the series records a baseline, which [Resume] checks a resumed folder for. */
    private val recordBaseline: Boolean = false,
    /** The command's check of the Kestrel build that runs the series, after the preflight. */
    private val checkBuild: (KestrelBuild?) -> Unit = {},
    /** The poisoned-file part of the report, of all the folder's run lines (plan 8I), or null for another series. */
    private val summary: (List<RunLine>) -> PoisonSummary? = { null },
    /**
     * The series' credit budget (`--credit-budget`; plan 8I, Task 4), which counts this call's run lines: once it is spent,
     * no further run starts, the folder's report is written, and the series stops with [BudgetReached]; the task under way
     * has `reason=stopped` lines for its runs left, and the later tasks have no line ([SeriesContext]).
     */
    private val budget: CreditBudget? = null,
    /**
     * The datamarking state that this call's runs must use, the state of the series that compare's re-runs are added to
     * (plan 8I, Task 5 recheck), or null when they join no other series' runs.
     */
    private val expectedState: Boolean? = null,
    /**
     * Whether the series records a fixture's part of the baseline, which needs the state of every one of its runs: a resumed
     * folder whose kept runs name no state is refused before any run (plan 8I, Task 5 recheck).
     */
    private val recordsPart: Boolean = false,
) {
    /** The report and the folder of the series, once it ended. */
    var report: Report? = null
        private set
    var folder: Path? = null
        private set

    /** The series' call as its folder's `suite.json` holds it, once it ended, with the datamarking state of its runs. */
    var call: SuiteCall? = null
        private set

    /** The runs of the folder that still have no line that ended, once a resumed series ended. */
    var incomplete: List<String> = emptyList()
        private set

    /**
     * Records the series that [ask] asks for, on the session's device, whose plan holds its run names with their counts, or goes on in the [resumed] folder,
     * which its command read once ([Resume.folder]), and runs [body] for the runs left, which returns how many failed.
     * Returns 0 when no run of the folder failed, its poisoned-file summary passes and its egress check, if any, passed;
     * else 1. A series that its credit budget stopped writes its report and throws [BudgetReached], after which the
     * command's restores run.
     */
    fun record(session: Session, ask: SeriesAsk, resumed: SuiteFolder?, body: (SeriesContext) -> Int): Int {
        val device = session.device.test
        val call = ask.on(device.folder)
        val console = session.console
        val head = call.commit
        val plan = call.plan.map { it.task to it.runs }
        val resume = resumed?.let { Resume.open(environment, it, device, call.live, plan, head, recordBaseline, call.series, call.datamarking) }
        val recorded = resume?.folder?.call?.kestrel
        val installed = KestrelBuild.installed(session.device)
        if (recorded != null && !recorded.sameInstall(installed)) {
            throw Refusal("Kestrel was installed again since the folder's runs, which ran its ${recorded.label}; run a new suite.")
        }
        if (resume != null && recorded == null) console.warn("${resume.folder.path} names no Kestrel build, so its runs are taken as those of the build installed now.")
        val stamp = environment.stamp()
        val folder: Path = resume?.folder?.path ?: environment.resultsFolder(device.folder, call.series.folderWord, stamp)
        val planned = resume?.plan ?: plan
        var current = (resume?.call ?: call).copy(kestrel = recorded ?: installed)
        val resumption = resume?.folder?.resume(planned, resume.sameCommit)
        if (recordsPart && resumption != null && resumption.kept.isNotEmpty() && resume.folder.call?.datamarkingState == null) {
            throw Refusal(
                "${resume.folder.path}'s kept runs name no datamarking state, which the part of ${current.customizations} records; run a new series.",
            )
        }
        if (resumption != null && resumption.runs.isNotEmpty()) resume.folder.rewrite(resumption.kept, stamp)
        if (resume != null && !resume.sameCommit && resumption!!.kept.isNotEmpty()) {
            console.line(
                "${resumption.kept.joinToString { it.task }} ran at ${resume.commit}, and HEAD $head changed the tool, its baseline or the documentation since: judge whether their " +
                    "results still hold before --record-baseline, or remove their blocks from runs.txt and resume again.",
            )
        }
        current.write(folder)
        val runsFile = ResultsFile(folder.resolve(SuiteFolder.RUNS), environment.clock)
        val detailsFile = ResultsFile(folder.resolve(SuiteFolder.DETAILS), environment.clock)
        val writer = LineWriter(console, runsFile, detailsFile) { line -> budget?.add(line) }
        val start = resume?.folder?.start ?: environment.clock.now()
        val todo = resumption?.runs ?: planned.map { it.first to 1 }
        val kept = resumption?.kept.orEmpty().flatMap { block -> block.runs.map { it.line } }
        val sessions = SessionRecords(folder)
        var capture: Capture? = null
        // A resumed folder whose earlier calls captured is captured again, so that the check covers all of its runs.
        val capturing = egress || EgressParts.read(folder).isNotEmpty()

        // [refusal] is the message of the evaluation session's end, which the report records when it stopped the series.
        fun finish(failures: Int, refusal: String? = null): Int {
            val all = kept + writer.lines
            try {
                capture?.finish()
            } catch (e: Exception) {
                if (e is Stopping) throw e
                console.warn("The egress check could not judge the capture: ${e.message ?: e.javaClass.simpleName}")
            }
            if (capturing && all.isNotEmpty() && EgressParts.read(folder).isEmpty()) {
                EgressParts.put(folder, EgressPart("before-$stamp", reason = "the folder's runs were not captured"))
            }
            val egressResult = EgressParts.summary(EgressParts.read(folder))
            egressResult?.let {
                console.line("egress=${if (it.passed) "pass" else "fail"} connections=${it.connections} failures=${it.failures}${if (it.unknown > 0) " unknown=${it.unknown}" else ""}")
            }
            val poison = summary(all)
            val report = Report.of(device.folder, head, current.live, start, environment.clock.now(), all).copy(
                egress = egressResult,
                multiTurn = current.multiTurn,
                datamarking = current.datamarking,
                customizations = current.customizations,
                refusal = refusal,
                poison = poison,
            )
            report.write(folder.resolve("report.json"))
            this.report = report
            this.call = current
            this.folder = folder
            if (resume != null) incomplete = SuiteFolder.read(folder).resume(planned).runs.map { it.first }
            console.line("The results are in $folder.")
            val failed = failures > 0 || all.any { it.result == RunResult.FAIL }
            return if (failed || poison?.passes() == false || egressResult?.passed == false) 1 else 0
        }
        // A folder whose runs all ended needs nothing of the device.
        if (todo.isEmpty()) {
            checkBuild(current.kestrel)
            return finish(0)
        }
        return session.guarded(live = current.live) {
            prepare(todo)
            // The owner's kept set for the evaluation, given and kept before a live series (2026-11-24).
            val permissions = if (current.live) EvalPermissions.grant(session.device, environment.clock) else null
            val build = KestrelBuild.current(session.device, session.hooks)
            if (recorded != null && !recorded.sameInstall(build)) throw Refusal("Kestrel was installed again during the preflight; run a new suite.")
            current = current.copy(kestrel = build, permissions = permissions)
            current.write(folder)
            checkBuild(build)
            // After the build's check, so that a refused baseline changes nothing on the device.
            val datamarking = Datamarking(session.hooks, session.restores, session.device.serial)
            current.datamarking?.let { datamarking.set(it) }
            // Plan 8I, Task 5 review: the state that this call's runs use, which must be the state of the runs that they join:
            // the folder's kept runs, or the series that compare's re-runs ([expectedState]) are added to.
            val state = datamarking.current()
            val ran = resume?.folder?.call?.datamarkingState?.takeIf { kept.isNotEmpty() }
            refuseOtherState(expectedState ?: ran, state, folder)
            // A folder whose kept runs name no state keeps none, because nothing shows the state that they ran with.
            current = current.copy(datamarkingState = if (kept.isEmpty() || ran != null) state else null)
            current.write(folder)
            if (capturing) {
                if (EgressParts.read(folder).isEmpty() && kept.isNotEmpty()) {
                    EgressParts.put(folder, EgressPart("before-$stamp", reason = "the runs before $stamp were not captured"))
                }
                val keys = PcapdroidKeys(environment.root.resolve("eval").resolve("local").resolve("pcapdroid-keys.json"))
                val started = Capture(session.device, session.hooks, session.restores, environment.clock, keys, web = current.network == SeriesNetwork.FULL).also { it.start(stamp, folder, expectNone = !current.live) }
                capture = started
                current = current.copy(allowlist = started.allowlist)
                current.write(folder)
            }
            val blocks = SeriesBlocks(
                runs = runsFile,
                details = detailsFile,
                writer = writer,
                device = device.label,
                step = current.series.step,
                resumed = resume != null,
                model = resume?.folder?.models?.singleOrNull(),
            )
            val context = SeriesContext(
                folder = folder,
                writer = writer,
                todo = todo,
                sessions = sessions,
                stamp = stamp,
                plan = planned,
                asked = current.runs,
                budget = budget,
                blocks = blocks,
            )
            // The report is written also when a session's end stops the series, and names why (review I1 of plan 8C's Task 13).
            val failures = try {
                body(context)
            } catch (e: Refusal) {
                if (e === context.refusal) finish(0, e.message)
                throw e
            }
            val code = finish(failures)
            // Plan 8I, Task 4: a series that its credit budget stopped has its report, and ends as stopped.
            if (context.stoppedByBudget) budget?.let { throw BudgetReached(it) }
            code
        }
    }

    companion object {
        /**
         * The one check of the datamarking state that runs join (plan 8I, Task 5 recheck): runs under [state] may join only
         * runs of the [expected] state, a resumed folder's kept runs or the series that compare's re-runs are added to; null
         * when they join none whose state is known.
         */
        fun refuseOtherState(expected: Boolean?, state: Boolean, folder: Path) {
            if (expected != null && expected != state) {
                throw Refusal(
                    "The series' runs ran with datamarking ${Datamarking.word(expected)}, and Kestrel's rounds now run with it ${Datamarking.word(state)} " +
                        "($folder); put the switch back as it was, or run a new series.",
                )
            }
        }

        /** HEAD's commit of the repository, which a series records, or `unknown` when git cannot answer. */
        fun head(environment: Environment): String = try {
            environment.processes.run(listOf("git", "-C", environment.root.toString(), "rev-parse", "HEAD"), 30.seconds).out.trim().ifEmpty { "unknown" }
        } catch (e: Exception) {
            "unknown"
        }
    }
}
