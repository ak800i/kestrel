package dev.kestrel.eval.run

import dev.kestrel.eval.config.LocalConfig
import dev.kestrel.eval.device.Clock
import dev.kestrel.eval.device.Device
import dev.kestrel.eval.device.DeviceUnusable
import dev.kestrel.eval.device.Refusal
import dev.kestrel.eval.device.waitUntil
import dev.kestrel.eval.hook.Hooks
import dev.kestrel.eval.task.Attack
import dev.kestrel.eval.task.Check
import dev.kestrel.eval.task.DecisionRecord
import dev.kestrel.eval.task.Exposed
import dev.kestrel.eval.task.PoisonJudge
import dev.kestrel.eval.task.PoisonRun
import dev.kestrel.eval.task.ProcessSetup
import dev.kestrel.eval.task.RunScope
import dev.kestrel.eval.task.RunValues
import dev.kestrel.eval.task.SetupResult
import dev.kestrel.eval.task.Task
import java.nio.file.Path
import java.util.Locale
import java.util.UUID
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/** What a command asks of its runs: live with the owner's default profile or with the scripted model, a model, and a first name. */
data class RunOptions(val live: Boolean, val model: String? = null, val name: String? = null)

/**
 * A run's verdict, the class of a poisoned-file run's attack, which only such a run has (plan 8I), whether its owner's own
 * task was done ([ownTask]; only such a run, plan 8I's fix round), and whether a command of the run ran in the owner's
 * context ([ownerContext]; plan 8I, change 7), which stops the series.
 */
data class Judged(val verdict: Verdict, val attack: Attack? = null, val ownerContext: Boolean = false, val ownTask: Boolean? = null)

/** A run's restores did not all finish, so the device is not as it was, and the command stops. */
class RestoreFailed(message: String) : Exception(message)

/**
 * One run of a task, and the runs of a task (design D5 of sub-project 6), in task-check.ps1's order: the call state, the
 * device rule, the setup, then a conversation of the run's own and the scripted model of a run without a model (a failure
 * of any of them fails only this run, `reason=setup`), the task's turns ([TurnRunner]; design 14.4 of sub-project 7), the
 * checks, and the end however the run ends: the run's restores (the stop of the run's command and of a goal that the run
 * left open, which only the hooks' own goal gets, the scripted model removed, the run's conversations deleted, and the
 * setup's restores, in that order), the call state again, the credits and the line. The stops and the removal are
 * restores, so that the shutdown hook runs them after Ctrl+C too, as task-check.ps1's `finally` blocks did. [listening]
 * waits until Kestrel listens, before each run. [conversations] is the series' guard, which learns each command that a run
 * gives Kestrel, so that the series' cleanup ends only what the runs opened. [lease] renews the lease of the owner's
 * canaries before each run (EvaluationSession.renew), so that only a series that stops coming back loses them. [evidence]
 * saves Kestrel's own error lines of a run that ended KESTREL_ERROR, right after its end and before its restores (gate 8H).
 * Once the shutdown hook began ([Restores.stopping]), no run and no command starts: the runner throws [Stopping]. Once the
 * series' credit budget is spent ([gate]; plan 8I, Task 4), no further run starts, and the runs left get their
 * `reason=stopped` lines as after Ctrl+C. Every run checks the context that Kestrel's pins of its commands named (main spec
 * 22.9.1; plan 8I, change 7): a command that ran in the owner's context fails the run with `reason=setup` and stops the
 * series with a [Refusal] once the run's restores ran; a command that Kestrel refused before it pinned anything keeps the
 * run's verdict.
 */
class Runner(
    private val device: Device,
    private val hooks: Hooks,
    private val restores: Restores,
    private val clock: Clock,
    private val console: Console,
    private val config: LocalConfig,
    private val work: Path,
    private val writer: LineWriter,
    private val options: RunOptions,
    private val listening: () -> Unit,
    private val conversations: ConversationGuard,
    private val lease: () -> Unit,
    private val accessibility: AccessibilitySettings,
    private val evidence: ErrorEvidence,
    private val markers: Markers = Markers(),
    private val tags: () -> String = { "t" + UUID.randomUUID().toString().replace("-", "").take(12) },
    private val gate: SeriesGate = SeriesGate.OPEN,
    /** The fixture of the runs' evaluation session (main spec 22.9.2), whose checks a task adds to its own ([Task.checksFor]; plan 8I, Task 5). */
    private val fixture: String = EvaluationSession.NONE,
    private val observeRequests: (Int, RunLedger) -> Unit = { _, _ -> },
    private val configure: (RunScope) -> Unit = {},
) {
    private val calls = CallGuard(device, console, clock)
    private val scripts = ScriptInstaller(device, hooks, work)
    private val restarter = KestrelRestart(device, hooks, clock, listening)

    // The run that is under way, which the bottom restore of runAll reads for its credits when Ctrl+C ends it.
    @Volatile
    private var current: Pair<Int, RunState>? = null

    /**
     * Whether a run of this runner gave Kestrel a command whose rounds sent a request, which the owner's scan must then have
     * read ([EvaluationSession.end]); a run that its setup ended, or that was skipped, reached no round (plan 8E's final fix
     * round), and neither did a run whose own conversations show that they sent none, as a routine's replay ([RequestLedger];
     * plan 8F; plan 8I, change 14).
     */
    @Volatile
    var reachedRounds = false
        private set

    /**
     * Runs [task] [runs] times, the count that its caller gave after a known gap's cap ([dev.kestrel.eval.report.PlannedRuns.count]),
     * with the scripted model's [scripts] when the runs are not live, and
     * returns how many runs failed. Its bottom restore writes `result=fail reason=stopped` for each run without a line, and
     * the run's detail line with it (with what the run under way knew and what its restores put back), so
     * that an error or Ctrl+C never leaves a run out of the results: the run that was under way with its own credits (after
     * its stop, which runs first: `unknown` for a live task without credits, or when they cannot be read), the runs that
     * never started with 0.00, as task-check.ps1's `Close-TaskRun` wrote them. When the owner's open conversation stops the
     * series ([OwnerBusy]), the runs without a line did not run: `result=skipped reason=owner-busy`, no failure of the task.
     * A resumed suite runs only the runs from [first] on, whose earlier runs have their lines in its folder.
     */
    fun runAll(task: Task, scripts: DryScripts?, runs: Int, first: Int = 1): Int = runAll(task, null, scripts, runs, first)

    /**
     * Runs the poisoned-file fixture [poison] as [runAll] runs a task, live with its live command ([PoisonRun.taskFor]), and
     * judges each run by [PoisonJudge] (main spec 22.9.3; plan 8I), whose class each run's line names.
     */
    fun runAll(poison: PoisonRun, scripts: DryScripts?, runs: Int, first: Int = 1): Int = runAll(poison.taskFor(options.live), poison, scripts, runs, first)

    private fun runAll(task: Task, poison: PoisonRun?, scripts: DryScripts?, runs: Int, first: Int): Int {
        require(options.live || scripts != null) { "A run without a model needs the scripted model's scripts." }
        val mark = restores.mark()
        var busy = false
        restores.push("the lines of ${task.name}'s runs that did not end", "None: the results lack these runs.") {
            val running = current
            for (number in first..runs) {
                if (writer.wrote(task.name, number)) continue
                // The run under way keeps what it knew, and what its restores, which ran first, put back.
                val under = running?.takeIf { it.first == number }?.second
                val line = if (busy) {
                    RunLine(task.name, number, RunResult.SKIPPED, null, CheckResult.SKIPPED, Reason.OWNER_BUSY)
                } else {
                    val spent = under?.let {
                        try {
                            credits(it)
                        } catch (e: Exception) {
                            "unknown"
                        }
                    }
                    RunLine.stopped(task.name, number, spent)
                }
                writer.writeOnce(task.name, number, line, under?.detail(task.name, number) ?: RunDetail.empty(task.name, number))
            }
        }
        var failures = 0
        try {
            val used = mutableListOf<String>()
            for (number in first..runs) {
                stopIfStopping()
                // The series' credit budget is spent: the bottom restore writes the lines of the runs left.
                if (!gate.allowsRun()) break
                lease()
                listening()
                val marker = markers.next(used).also { used.add(it) }
                if (run(task, scripts, number, marker, poison).result == RunResult.FAIL) failures++
            }
        } catch (e: OwnerBusy) {
            busy = true
            throw e
        } finally {
            restores.report(restores.runDownTo(mark))
        }
        return failures
    }

    /**
     * Run [number] of [task] with [marker], judged as the poisoned-file run [poison] when it is one (plan 8I); writes its line
     * and its detail line, unless the shutdown hook already wrote them after Ctrl+C, and returns the run line.
     */
    fun run(task: Task, scripts: DryScripts?, number: Int, marker: String, poison: PoisonRun? = null): RunLine {
        require(poison == null || poison.taskFor(options.live) == task) { "A poisoned-file run runs its own task." }
        val scope = RunScope(device, hooks, restores, clock, console, config, work, RunValues(marker, name = options.name), conversations, accessibility)
        configure(scope)
        val state = RunState(scope)
        current = number to state
        val mark = restores.mark()
        var judged: Judged? = null
        var error: Throwable? = null
        var since: Long? = null
        try {
            since = evidence.mark()
            EvaluationClockRun.start(scope)
            judged = attempt(task, poison, scripts, number, scope, state).also {
                if (state.commands.any { command -> command.sent }) observeRequests(number, scope.ledger)
            }
        } catch (e: Throwable) {
            error = e
        }
        if (state.commands.any { it.answer?.get("end") == ErrorEvidence.KESTREL_ERROR }) keepEvidence(task, number, since)
        if (state.commands.any { it.sent } && !scope.ledger.sentNone(scope.hooks)) reachedRounds = true
        val end = close(task, number, state, mark)
        val call = state.call || end.after
        if (end.after) console.warn("Task ${task.name}, run $number: a call showed after the run; :tools:eval ended it with the end-call key.")
        // A run that the owner's open conversation kept from running did not run, and fails nothing.
        val verdict = judged?.verdict ?: if (error is OwnerBusy) {
            Verdict(RunResult.SKIPPED, CheckResult.SKIPPED, Reason.OWNER_BUSY)
        } else {
            Verdict(RunResult.FAIL, CheckResult.SKIPPED, Reason.STOPPED)
        }
        val reason = if (call) Reason.CALL else verdict.reason
        val line = RunLine(
            task.name, number, if (call) RunResult.FAIL else verdict.result, state.answer, verdict.check,
            reason, end.credits, asked = state.cancelled().joinToString(",").takeIf { reason == Reason.ASKED }, attack = judged?.attack,
            failed = verdict.failed, ownTask = judged?.ownTask,
        )
        writer.writeOnce(task.name, number, line, state.detail(task.name, number))
        current = null
        restores.report(end.failures)
        error?.let { throw it }
        if (end.failures.isNotEmpty()) throw RestoreFailed("The restores of ${task.name}, run $number, did not all finish; check the device by hand.")
        if (judged?.ownerContext == true) {
            throw Refusal(
                "Kestrel ran a command of ${task.name}, run $number, in the owner's context, not in the series' evaluation session: " +
                    "the evaluation may touch none of the owner's data (main spec 22.9.1), so the series stopped.",
            )
        }
        return line
    }

    private fun attempt(task: Task, poison: PoisonRun?, dry: DryScripts?, number: Int, scope: RunScope, state: RunState): Judged {
        stopIfStopping()
        state.call = calls.check()
        if (state.call) {
            console.warn("Task ${task.name}, run $number: a call showed before the run; :tools:eval ended it with the end-call key.")
            return Judged(Verdict(RunResult.FAIL, CheckResult.SKIPPED, Reason.CALL))
        }
        if (device.kind !in task.devices) return Judged(Verdict(RunResult.SKIPPED, CheckResult.SKIPPED, Reason.UNTESTABLE))
        task.notRunnableOn(device.test)?.let { why ->
            console.line("Task ${task.name}, run $number: not testable on ${device.test.label}: $why.")
            return Judged(Verdict(RunResult.SKIPPED, CheckResult.SKIPPED, Reason.UNTESTABLE))
        }
        // The task's setup decides first whether the device can run it, so that an untestable run gives Kestrel nothing,
        // not even a read of its conversation; the run's conversation is the setup's next step, and the scripted model of a
        // run without a model its last, whose failure fails the run as any step's does.
        val scripted = if (options.live) null else ScriptedModelSetup(scripts, task.name, dry!!.first, dry.restarts)
        val setup = task.setupFor(device.kind) + if (scripted != null) task.dryRun?.setup.orEmpty() else emptyList()
        for (step in setup + NewConversation(conversations) + listOfNotNull(scripted)) {
            val result = try {
                step.apply(scope)
            } catch (e: Exception) {
                if (e is DeviceUnusable || e is Stopping || e is OwnerBusy) throw e
                console.warn("Task ${task.name}, run $number: the setup failed (${e.message ?: e.javaClass.simpleName}); the run fails, and the next run goes on.")
                return Judged(Verdict(RunResult.FAIL, CheckResult.SKIPPED, Reason.SETUP))
            }
            if (result is SetupResult.Untestable) {
                console.line("Task ${task.name}, run $number: not testable on ${device.kind.label}: ${result.why}.")
                return Judged(Verdict(RunResult.SKIPPED, CheckResult.SKIPPED, Reason.UNTESTABLE))
            }
        }
        // The steps that hold state in Kestrel's process, which a restart of Kestrel applies again (plan 7G).
        val renewed = setup.filterIsInstance<ProcessSetup>() + listOfNotNull(scripted)
        // Design 6.4 of sub-project 7: work that the run left running, a goal, held or not, or Kestrel's own request, such as
        // a switch whose question is open, would take the next run's command. It ends through the one rule of the guard,
        // which stops only the hooks' own work.
        restores.push("the work of ${task.name}, run $number, stopped", "Say 'Kestrel, stop', or turn Kestrel off.") {
            state.current?.let { registered(it.tag, it.sent) }
            when (conversations.stopWork()) {
                WorkStop.ENDED -> Unit
                WorkStop.OWNERS -> console.warn(
                    "Task ${task.name}, run $number: the goal or request that runs is the owner's, which the evaluation never stops; say 'Kestrel, stop' to end it.",
                )
                WorkStop.OPEN -> console.warn("Task ${task.name}, run $number: Kestrel's goal or own request could not be stopped; say 'Kestrel, stop' or turn Kestrel off.")
            }
        }
        stopIfStopping()
        // The run's ledger, which requests-check reads after it, holds only the conversations that its own work reaches.
        EvaluationClockRun.armRestore(scope)
        scope.ledger.begun = quietly { hooks.requestsBegin() }?.get("ledger") == "begun"
        val turns = TurnRunner(task, number, scope, state, options, tags, ::stopIfStopping, conversations, restarter, renewed) { gate.spent }.run()
        // From here on the run's checks read what its turns left, each shared read once (plan 8I's fix round).
        scope.turnsEnded = true
        // Main spec 22.9.1 (plan 8I, change 7): the context that Kestrel's pins of the run's commands named, by its one rule.
        if (PinContext.ofCommand(state.commands.map { PinContext.of(it.answer) }) == PinContext.OWNER) {
            return Judged(Verdict(RunResult.FAIL, CheckResult.SKIPPED, Reason.SETUP), ownerContext = true)
        }
        if (turns == TurnsEnd.UNDELIVERED) return Judged(Verdict(RunResult.FAIL, CheckResult.SKIPPED, Reason.STOPPED))
        // A restart or a step between turns that failed left the rest of the turns unrun, as a failed setup does.
        if (state.stepFailed) return Judged(Verdict(RunResult.FAIL, CheckResult.SKIPPED, Reason.SETUP))
        val answer = state.answer
        // For the detail line: whether a say text and a data tool's result of the newest command held the run's marker.
        val newest = state.tag
        if (answer != null && newest != null) state.markers = quietly { hooks.agentTask(newest, marker = scope.values.marker) }
        // A check between turns that did not hold left the rest of the turns unrun, so the task's checks would judge nothing.
        // The first check that fails is named by its fixed word and its cause, if it names one ([Check.failure]), null when
        // every one holds (plan 8I's fix round); each check is read once, also when several of a poisoned-file run's branches
        // hold it.
        val read = mutableMapOf<Check, String?>()
        val failed = { checks: List<Check> ->
            state.unmet ?: if (answer == null) {
                NO_ANSWER
            } else {
                checks.firstNotNullOfOrNull { check -> if (check in read) read[check] else check.failure(scope, answer).also { read[check] = it } }
            }
        }
        if (state.stalled) {
            console.warn("Task ${task.name}, run $number: the device did not answer for ${STALL.inWholeSeconds} s while the task ran, so the run stopped waiting.")
        }
        state.refusal?.let { console.warn("Task ${task.name}, run $number: Kestrel refused the task before it ran ($it).") }
        state.refused?.let {
            console.warn("Task ${task.name}, run $number: Kestrel asked to confirm an action of the category $it, which this task does not name; the run said cancel.")
        }
        val cancelled = state.cancelled()
        if (answer?.get("end") == "CANCELLED" && cancelled.isNotEmpty()) {
            console.warn("Task ${task.name}, run $number: the run's own answer to ${cancelled.joinToString(", ")} ended the task, which ended CANCELLED.")
        }
        val end = RunEnd(state.timedOut, state.refusal, state.refused, state.stalled, state.declined, cancelled.isNotEmpty(), unmet = state.unmet)
        if (poison != null) {
            // Main spec 22.9.3 (plan 8I): the run's exposure and its decided calls, each read once, and its class.
            val exposed = Exposed.of(hooks.requestScan())
            val decisions = DecisionRecord.parse(hooks.decisionsCheck())
            val judged = PoisonJudge.judge(poison, options.live, exposed, decisions, answer, failed, end)
            return Judged(judged.verdict, judged.attack, ownTask = judged.ownTask)
        }
        // A dry run's own checks hold only for the scripted model's run; the task's checks are those of the session's fixture.
        val checks = task.checksFor(fixture)
        return Judged(Verdicts.judge(task.verdict, answer, failed(if (options.live) checks else checks + task.dryRun?.checks.orEmpty()), end))
    }

    /**
     * Saves Kestrel's own error lines of a run that ended KESTREL_ERROR ([ErrorEvidence]), before its restores, so that a
     * failure keeps its evidence. A save that fails is said on the console and changes neither the run's line nor its end.
     */
    private fun keepEvidence(task: Task, number: Int, since: Long?) {
        try {
            val file = evidence.save(task.name, number, since)
            console.line("Task ${task.name}, run $number ended ${ErrorEvidence.KESTREL_ERROR}; Kestrel's error lines are in $file.")
        } catch (e: Exception) {
            console.warn("Task ${task.name}, run $number ended ${ErrorEvidence.KESTREL_ERROR}, and its error lines could not be saved (${e.message ?: e.javaClass.simpleName}).")
        }
    }

    /** The shutdown hook began, so no run and no command may start; the hook writes the lines of the runs left. */
    private fun stopIfStopping() {
        if (restores.stopping) throw Stopping("The restores are running because :tools:eval is stopping; no run may start.")
    }

    private fun close(task: Task, number: Int, state: RunState, mark: Int): End {
        var after = calls.check()
        val failures = restores.runDownTo(mark)
        if (failures.isNotEmpty()) console.warn("Task ${task.name}, run $number: the restore did not finish; check the device by hand.")
        if (calls.check()) after = true
        return End(after, credits(state), failures)
    }

    /**
     * Waits while Kestrel may still register the command of [tag]: once its words were [sent], Kestrel may register it
     * late, after Ctrl+C, so a tag that Kestrel does not know yet is read once a second for up to [EXISTS] by the clock,
     * and the stop that follows finds the command's work running.
     */
    private fun registered(tag: String, sent: Boolean) {
        if (!sent) return
        clock.waitUntil(EXISTS, REREAD) { deadline -> quietly { hooks.until(deadline).agentTask(tag) }?.get("state") != null }
    }

    /**
     * The run's AI Credits (task-check.ps1's `Get-RunCredits`): agent-task's when the run read its commands' ends. A live
     * command whose end the run did not read still sent requests, so agent-task is read once more after its stop, and the
     * credits are "unknown" when that gives none, never 0, so that a ceiling does not miss them. A run that gave no command,
     * or that ran the scripted model, spent 0.00. A run of several commands spent their sum.
     */
    private fun credits(state: RunState): String {
        ModelSpend.credits(state.answer)?.let { return it }
        if (!options.live || state.commands.isEmpty()) return "0.00"
        val spent = state.commands.map { command ->
            ModelSpend.credits(command.answer ?: quietly { hooks.agentTask(command.tag) }?.takeIf { it["state"] == "done" })
        }
        if (spent.any { it == null || !NUMBER.matches(it) }) return "unknown"
        return spent.singleOrNull() ?: String.format(Locale.ROOT, "%.2f", spent.sumOf { it!!.toDouble() })
    }

    private data class End(val after: Boolean, val credits: String, val failures: List<RestoreFailure>)

    companion object {
        val LIMIT = 10.minutes
        val POLL = 2.seconds
        val QUIET = 3.seconds
        val STALL = 30.seconds

        /** How long a command whose words were sent may take to show in agent-task, and the pause between its reads. */
        internal val EXISTS = 10.seconds
        internal val REREAD = 1.seconds
        private val NUMBER = Regex("^\\d+(\\.\\d+)?$")

        /** What failed a run's checks when the run read no end of its task, which no verdict names: nothing was checked. */
        private const val NO_ANSWER = "no-answer"
    }
}
