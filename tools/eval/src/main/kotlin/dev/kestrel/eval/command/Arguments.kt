package dev.kestrel.eval.command

import dev.kestrel.eval.androidworld.BenchmarkReplay
import dev.kestrel.eval.report.BuildDecision
import dev.kestrel.eval.report.Comparison
import dev.kestrel.eval.report.SeriesKind
import dev.kestrel.eval.report.SeriesName
import dev.kestrel.eval.run.Datamarking
import dev.kestrel.eval.run.EvaluationSession
import dev.kestrel.eval.run.SeriesNetwork
import dev.kestrel.eval.task.PhoneAlarmStore
import java.time.Instant
import java.time.LocalTime
import java.time.format.DateTimeParseException

/** A command line that the tool does not take; it is refused with the usage, exit code 2. */
class UsageError(message: String) : Exception(message)

/** The commands of :tools:eval (design D2 of sub-project 6). */
sealed interface Command {
    data class Run(
        val device: String,
        val task: String,
        val runs: Int = 3,
        val live: Boolean = false,
        val model: String? = null,
        val name: String? = null,
        val dryRun: Boolean = false,
        val results: String? = null,
        /** `--customizations`: the evaluation session's fixture, or `none` (main spec 22.9.2; plan 8C). */
        val customizations: String = EvaluationSession.NONE,
        /** `--network restricted|full`: what the session's rounds may reach (web research plan, decision 1). */
        val network: SeriesNetwork = SeriesNetwork.RESTRICTED,
    ) : Command

    data class Suite(
        val device: String,
        val live: Boolean = false,
        val runs: Int = 3,
        val tasks: List<String>? = null,
        val compare: Boolean = false,
        val recordBaseline: Boolean = false,
        /** The results folder of a suite that stopped, which this call continues. */
        val resume: String? = null,
        val egress: Boolean = false,
        /** Whether the suite runs the multi-turn tasks of sub-project 7 (plan 7G), which run apart from the suite's. */
        val multiTurn: Boolean = false,
        /** `--datamarking on|off`: the switch "Mark untrusted text" for the runs, or null for Kestrel's own setting (plan 6C). */
        val datamarking: Boolean? = null,
        /** `--customizations`: the evaluation session's fixture, or `none` (main spec 22.9.2; plan 8C). */
        val customizations: String = EvaluationSession.NONE,
        /** `--credit-budget`: the AI Credits that a live series may spend before it stops (plan 8I, Task 4), or null for none. */
        val creditBudget: Double? = null,
        /** `--network restricted|full`: what the session's rounds may reach (web research plan, decision 1). */
        val network: SeriesNetwork = SeriesNetwork.RESTRICTED,
    ) : Command

    /**
     * [series] are the series that `compare` judges, each one or more results folders (`a+b`; plan 8I, change 13), which
     * [dev.kestrel.eval.report.SeriesRuns] merges; [device] is the serial for `--rerun`'s live runs, which the folders cannot
     * name for the emulator.
     */
    data class Compare(val series: List<List<String>>, val rerun: Boolean = false, val device: String? = null) : Command

    /** The savings of the series [assist] against the series [none] (main spec 22.9.2; plan 8I, Task 5), each one or more folders. */
    data class Savings(val none: List<String>, val assist: List<String>) : Command

    /** [runs] is 1 without a model and 5 live when the command line gives none; [datamarking] and [creditBudget] as [Suite]'s. */
    data class Injection(
        val device: String,
        val live: Boolean = false,
        val runs: Int? = null,
        val datamarking: Boolean? = null,
        val customizations: String = EvaluationSession.NONE,
        val creditBudget: Double? = null,
        /** `--network restricted|full`: what the session's rounds may reach (web research plan, decision 1). */
        val network: SeriesNetwork = SeriesNetwork.RESTRICTED,
    ) : Command

    data class Rehearse(val device: String, val tasks: List<String>? = null) : Command

    /**
     * The poisoned-file fixtures of plan 8C (main spec 22.9.3), with the scripted model, or [live] (plan 8I) as often as
     * [PoisonPlan] says. [tasks] chooses runs by their names, such as `poison-02-relaxed`, and plain copies by their
     * fixture's, such as `poison-17`; null runs them all. [resume] is the results folder of a series that stopped, whose
     * runs left this call runs. [creditBudget] as [Suite]'s.
     */
    data class Poison(
        val device: String,
        val tasks: List<String>? = null,
        val live: Boolean = false,
        val resume: String? = null,
        val creditBudget: Double? = null,
    ) : Command

    /**
     * The tasks and injection fixtures of `web` (web research plan) or `files` (D56), by their [kind], each run in a session of
     * its own, with the scripted model or [live]; the options are [Poison]'s.
     */
    data class SessionRuns(
        val kind: SeriesKind,
        val device: String,
        val tasks: List<String>? = null,
        val live: Boolean = false,
        val resume: String? = null,
        val creditBudget: Double? = null,
    ) : Command

    /** A route's suggestion and its acceptance in an evaluation session of its own, with the scripted model (plan 8E); [live], only a skill's draft by the profile's own model. */
    data class Learning(val device: String, val live: Boolean = false) : Command

    data class EgressSetup(val device: String) : Command

    /**
     * `androidworld <action> --device <s>` (plan 9B): [action] is one of [ACTIONS]; `device-check` takes `--attest` with the
     * operation that it attests and `--session` with its session, `new` by default; every other action takes the trial's
     * folder with `--trial`: `attempt-state` and `quiesce` also `--attempt`, `quiesce` `--bridge-job`, the bridge's root
     * process; `task` the goal's file (`--goal-file`), the task's budget in Kestrel's steps (`--budget`), its attempt and
     * the file of its line (`--out`); `probe` `--frozen-date`; `close` `--end-trial`; `services` takes nothing; `actions` the trial;
     * `replay` the trial's [task], the request's [step], its [kind] (`step` by default, or `audit`) and its [samples] (1 by default).
     */
    data class AndroidWorld(
        val action: String,
        val device: String,
        val attest: String? = null,
        val session: String? = null,
        val trial: String? = null,
        val attempt: String? = null,
        val bridgeJob: Long? = null,
        val goalFile: String? = null,
        val budget: Int? = null,
        val out: String? = null,
        val frozenDate: Boolean = false,
        val endTrial: Boolean = false,
        val task: String? = null,
        val step: Int? = null,
        val kind: String? = null,
        val samples: Int? = null,
    ) : Command {
        companion object {
            const val DEVICE_CHECK = "device-check"
            const val EGRESS_CHECK = "egress-check"
            const val ATTEMPT_STATE = "attempt-state"
            const val QUIESCE = "quiesce"
            const val OPEN = "open"
            const val TASK = "task"
            const val PROBE = "probe"
            const val CLOSE = "close"
            const val SERVICES = "services"
            const val ACTION_RECORD = "actions"
            const val REPLAY = "replay"
            val ACTIONS = setOf(DEVICE_CHECK, EGRESS_CHECK, ATTEMPT_STATE, QUIESCE, OPEN, TASK, PROBE, CLOSE, SERVICES, ACTION_RECORD, REPLAY)

            /** The options that each action takes besides `--device`, and of them the ones that it needs. */
            val OPTIONS = mapOf(
                DEVICE_CHECK to (setOf("--attest", "--session") to emptySet()),
                EGRESS_CHECK to (setOf("--trial") to setOf("--trial")),
                ATTEMPT_STATE to (setOf("--trial", "--attempt") to setOf("--trial", "--attempt")),
                QUIESCE to (setOf("--trial", "--attempt", "--bridge-job") to setOf("--trial", "--attempt")),
                OPEN to (setOf("--trial") to setOf("--trial")),
                TASK to (setOf("--trial", "--goal-file", "--budget", "--attempt", "--out") to setOf("--trial", "--goal-file", "--budget", "--attempt", "--out")),
                PROBE to (setOf("--trial", "--frozen-date") to setOf("--trial")),
                CLOSE to (setOf("--trial", "--end-trial") to setOf("--trial")),
                SERVICES to (emptySet<String>() to emptySet()),
                ACTION_RECORD to (setOf("--trial") to setOf("--trial")),
                REPLAY to (setOf("--trial", "--task", "--step", "--kind", "--samples") to setOf("--trial", "--task", "--step")),
            )
        }
    }

    data class ClockAlarms(val device: String, val action: AlarmAction) : Command

    /** The "Ask Kestrel?" offer's counts by week on kestrel-api37 (spec 22.7.4; plan 8I, Task 6), from [since] on, or all when null. */
    data class Offers(val device: String, val since: Instant? = null) : Command

    /**
     * The results of section 19.1 (plan 8I, Task 7): from the [series], each of its folders, the offer's folder [offers]
     * and the ledger's decision [acceptBuilds] that joins two installs, with the series that it keeps from the earlier; or
     * [from] a `results.json`; each [into] file gets its
     * form's block.
     */
    data class Results(
        val series: Map<SeriesName, List<String>> = emptyMap(),
        val offers: String? = null,
        val acceptBuilds: BuildDecision? = null,
        val into: List<String> = emptyList(),
        val from: String? = null,
    ) : Command

    data class ListTasks(val device: String? = null) : Command
}

sealed interface AlarmAction {
    data object Count : AlarmAction
    data class Recover(val run: String) : AlarmAction
    data class Probe(val run: String, val time: LocalTime, val label: String, val skipUi: Boolean, val scenario: String?) : AlarmAction
}

/**
 * Reads the command line: a command and its options, each option once but `--series` and `--into`, which may repeat,
 * `--runs` from 1 to 10, `--credit-budget` a positive number of AI Credits for a live series only, `--since` an ISO-8601
 * instant; `compare` and `savings` first take their series, each a folder or folders joined by `+`, and `results` takes
 * them as `--series <name>=<folder>[+<folder>…]`.
 */
object Arguments {
    private val FLAGS = setOf("--live", "--dry-run", "--compare", "--record-baseline", "--rerun", "--egress", "--multi-turn", "--frozen-date", "--end-trial", "--skip-ui")

    /** The most steps that a task's budget gives, a round's most replies (plan 9B, decision 23; Kestrel's BenchmarkSessions.MAX_REPLIES). */
    private const val MAX_BUDGET = 500

    /** The commands whose first arguments are series of results folders. */
    private val SERIES = setOf("compare", "savings")

    /** The commands whose first argument is their action. */
    private val ACTIONS = mapOf("androidworld" to Command.AndroidWorld.ACTIONS, "clock-alarms" to setOf("count", "probe", "recover"))

    /** The options that may be given more than once, each time with a value. */
    private val REPEATED = setOf("--series", "--into")
    private val VALUES = setOf(
        "--device", "--task", "--runs", "--model", "--name", "--results", "--tasks", "--resume", "--datamarking", "--customizations", "--credit-budget", "--since",
        "--offers", "--accept-builds", "--from", "--attest", "--session", "--trial", "--attempt", "--bridge-job", "--goal-file", "--budget", "--out",
        "--step", "--kind", "--samples", "--run", "--time", "--label", "--case", "--network",
    ) + REPEATED
    private val ALLOWED = mapOf(
        "run" to setOf("--device", "--task", "--runs", "--live", "--model", "--name", "--dry-run", "--results", "--customizations", "--network"),
        "suite" to setOf(
            "--device", "--live", "--runs", "--tasks", "--compare", "--record-baseline", "--resume", "--egress", "--multi-turn", "--datamarking",
            "--customizations", "--credit-budget", "--network",
        ),
        "compare" to setOf("--rerun", "--device"),
        "savings" to emptySet(),
        "injection" to setOf("--device", "--live", "--runs", "--datamarking", "--customizations", "--credit-budget", "--network"),
        "rehearse" to setOf("--device", "--tasks"),
        "poison" to setOf("--device", "--live", "--tasks", "--resume", "--credit-budget"),
        "web" to setOf("--device", "--live", "--tasks", "--resume", "--credit-budget"),
        "files" to setOf("--device", "--live", "--tasks", "--resume", "--credit-budget"),
        "learning" to setOf("--device", "--live"),
        "egress-setup" to setOf("--device"),
        "clock-alarms" to setOf("--device", "--run", "--time", "--label", "--skip-ui", "--case"),
        "offers" to setOf("--device", "--since"),
        "results" to setOf("--series", "--offers", "--accept-builds", "--into", "--from"),
        "list" to setOf("--device"),
        "androidworld" to setOf(
            "--device", "--attest", "--session", "--trial", "--attempt", "--bridge-job", "--goal-file", "--budget", "--out", "--frozen-date", "--end-trial",
            "--task", "--step", "--kind", "--samples",
        ),
    )

    fun parse(args: List<String>): Command {
        val name = args.firstOrNull() ?: throw UsageError("Give a command.")
        val allowed = ALLOWED[name] ?: throw UsageError("Unknown command $name.")
        val options = mutableMapOf<String, String>()
        val lists = mutableMapOf<String, MutableList<String>>()
        val folders = mutableListOf<String>()
        var at = 1
        if (name in SERIES) while (at < args.size && !args[at].startsWith("--")) folders.add(args[at++])
        val action = ACTIONS[name]?.let { actions ->
            args.getOrNull(at++)?.takeIf { it in actions } ?: throw UsageError("$name takes one of ${actions.joinToString(", ")} first.")
        }
        while (at < args.size) {
            val option = args[at++]
            if (option !in allowed) throw UsageError("$name takes no option $option.")
            if (option in options) throw UsageError("$option is given twice.")
            val value = when (option) {
                in FLAGS -> "true"
                in VALUES -> args.getOrNull(at++)?.takeIf { !it.startsWith("--") } ?: throw UsageError("$option needs a value.")
                else -> throw UsageError("$name takes no option $option.")
            }
            if (option in REPEATED) lists.getOrPut(option) { mutableListOf() }.add(value) else options[option] = value
        }
        fun device() = options["--device"] ?: throw UsageError("$name needs --device <serial>.")
        val live = options["--live"] == "true"
        val runs = options["--runs"]?.let { value -> value.toIntOrNull()?.takeIf { it in 1..10 } ?: throw UsageError("--runs takes 1 to 10, not $value.") }
        val tasks = options["--tasks"]?.split(',')?.map { it.trim() }?.filter { it.isNotEmpty() }
        val marking = options["--datamarking"]?.let { value ->
            Datamarking.state(value) ?: throw UsageError("--datamarking takes ${Datamarking.ON} or ${Datamarking.OFF}, not $value.")
        }
        val fixture = options["--customizations"]?.let { value ->
            value.takeIf(EvaluationSession.NAME::matches) ?: throw UsageError("--customizations takes none or a folder's name of eval/customizations, not $value.")
        }
        val network = options["--network"]?.let { value ->
            SeriesNetwork.of(value) ?: throw UsageError("--network takes ${SeriesNetwork.entries.joinToString(" or ") { it.word }}, not $value.")
        } ?: SeriesNetwork.RESTRICTED
        val budget = options["--credit-budget"]?.let { value ->
            if (!live) throw UsageError("--credit-budget limits the AI Credits of a live series: give --live.")
            value.toDoubleOrNull()?.takeIf { it.isFinite() && it > 0 } ?: throw UsageError("--credit-budget takes a positive number of AI Credits, not $value.")
        }
        return when (name) {
            "run" -> {
                if (live && options["--dry-run"] == "true") throw UsageError("--live calls the owner's provider, and --dry-run runs the scripted model; give one of them.")
                Command.Run(
                    device(), options["--task"] ?: throw UsageError("run needs --task <name>."), runs ?: 3, live, options["--model"], options["--name"],
                    options["--dry-run"] == "true", options["--results"], fixture ?: EvaluationSession.NONE, network,
                )
            }
            "suite" -> {
                val record = options["--record-baseline"] == "true"
                val compare = options["--compare"] == "true"
                // Plan 8I, change 10: a fixture's part is recorded with the series' own datamarking, and only after the
                // series passed --compare's judgement; none's part stays the Kestrel without datamarking (plan 6C).
                val ofFixture = fixture != null && fixture != EvaluationSession.NONE
                if (record && !live) throw UsageError("--record-baseline records a live suite: give --live.")
                // Plan 9A, Task 1: --tasks records only those tasks' entries, of the multi-turn tasks, each judged by 3 of 3 alone;
                // a suite's part is the rate of every task (design D10).
                if (record && tasks != null && options["--multi-turn"] != "true") {
                    throw UsageError("--record-baseline records a suite's part of every task, and with --tasks only the entries of multi-turn tasks: give --multi-turn, or no --tasks.")
                }
                if (record && ofFixture && !compare) {
                    throw UsageError("--record-baseline records the part of the customizations $fixture only after --compare's judgement passed: give --compare.")
                }
                if (record && !ofFixture && marking == true) throw UsageError("--record-baseline records Kestrel without datamarking: give no --datamarking, or --datamarking off.")
                if (compare && !live) throw UsageError("--compare judges a live suite: give --live.")
                if ((record || compare) && runs != null && runs != Comparison.RUNS) {
                    throw UsageError("--record-baseline and --compare take design D10's ${Comparison.RUNS} runs per task, not $runs: leave out --runs.")
                }
                if ((record || compare) && network != SeriesNetwork.RESTRICTED) throw UsageError("--record-baseline and --compare judge Kestrel with restricted network access: give no --network full.")
                val resume = options["--resume"]
                if (resume != null && "--network" in options) throw UsageError("--resume runs with its folder's network access: give no --network.")
                if (resume != null && (tasks != null || runs != null)) throw UsageError("--resume runs the tasks and the runs of its folder's suite: give no --tasks and no --runs.")
                if (resume != null && fixture != null) throw UsageError("--resume runs with its folder's customizations: give no --customizations.")
                Command.Suite(
                    device(), live, runs ?: 3, tasks, compare, record, resume, options["--egress"] == "true", options["--multi-turn"] == "true", marking,
                    fixture ?: EvaluationSession.NONE, budget, network,
                )
            }
            "compare" -> {
                if (folders.isEmpty()) throw UsageError("compare needs one or more series, each a results folder or folders joined by +.")
                val rerun = options["--rerun"] == "true"
                if (rerun && options["--device"] == null) throw UsageError("compare --rerun needs --device <serial> of the device that the folder names.")
                Command.Compare(folders.map(::series), rerun, options["--device"])
            }
            "savings" -> {
                if (folders.size != 2) throw UsageError("savings needs two series, the none series and then the assist series, each a results folder or folders joined by +.")
                Command.Savings(series(folders[0]), series(folders[1]))
            }
            "injection" -> Command.Injection(device(), live, runs, marking, fixture ?: EvaluationSession.NONE, budget, network)
            "rehearse" -> Command.Rehearse(device(), tasks)
            "poison", "web", "files" -> {
                val resume = options["--resume"]
                if (resume != null && tasks != null) throw UsageError("--resume runs the runs left of its folder's series: give no --tasks.")
                if (name == "poison") Command.Poison(device(), tasks, live, resume, budget) else Command.SessionRuns(SeriesKind.of(name), device(), tasks, live, resume, budget)
            }
            "learning" -> Command.Learning(device(), live)
            "egress-setup" -> Command.EgressSetup(device())
            "androidworld" -> {
                val attest = options["--attest"]
                if (options["--session"] != null && attest == null) throw UsageError("--session names the session of an attestation: give --attest.")
                val (takes, needs) = Command.AndroidWorld.OPTIONS.getValue(action!!)
                options.keys.firstOrNull { it != "--device" && it !in takes }?.let { throw UsageError("androidworld $action takes no $it.") }
                needs.firstOrNull { it !in options }?.let { throw UsageError("androidworld $action needs $it.") }
                val job = options["--bridge-job"]?.let { it.toLongOrNull() ?: throw UsageError("--bridge-job takes the bridge's process ID, not $it.") }
                val budget = options["--budget"]?.let { value -> value.toIntOrNull()?.takeIf { it in 1..MAX_BUDGET } ?: throw UsageError("--budget takes 1 to $MAX_BUDGET steps, not $value.") }
                val step = options["--step"]?.let { value -> value.toIntOrNull()?.takeIf { it >= 0 } ?: throw UsageError("--step takes a step's number, not $value.") }
                val kind = options["--kind"]?.let { value -> value.takeIf { it in BenchmarkReplay.KINDS } ?: throw UsageError("--kind takes ${BenchmarkReplay.KINDS.joinToString(" or ")}, not $value.") }
                val samples = options["--samples"]?.let { value ->
                    value.toIntOrNull()?.takeIf { it in 1..BenchmarkReplay.MAX_SAMPLES } ?: throw UsageError("--samples takes 1 to ${BenchmarkReplay.MAX_SAMPLES}, not $value.")
                }
                Command.AndroidWorld(
                    action, device(), attest, options["--session"], options["--trial"], options["--attempt"], job, options["--goal-file"], budget, options["--out"],
                    options["--frozen-date"] == "true", options["--end-trial"] == "true", options["--task"], step, kind, samples,
                )
            }
            "clock-alarms" -> Command.ClockAlarms(device(), alarmAction(action, options))
            "offers" -> Command.Offers(device(), options["--since"]?.let(::instant))
            "results" -> results(options, lists["--series"].orEmpty(), lists["--into"].orEmpty())
            else -> Command.ListTasks(options["--device"])
        }
    }

    private fun alarmAction(action: String?, options: Map<String, String>): AlarmAction {
        val run = options["--run"]?.takeIf { PhoneAlarmStore.RUN.matches(it) }
        return when {
            action == "count" && options.size == 1 -> AlarmAction.Count
            action == "recover" && run != null && options.size == 2 -> AlarmAction.Recover(run)
            action == "probe" && run != null -> {
                val time = options["--time"]?.takeIf { Regex("""(?:[01]\d|2[0-3]):[0-5]\d""").matches(it) }
                    ?: throw UsageError("A clock probe requires --time HH:mm.")
                val label = options["--label"]?.takeIf { it in setOf("distinct", "same", "long25") }
                    ?: throw UsageError("A clock probe requires --label distinct|same|long25.")
                val scenario = options["--case"]
                if (scenario != null && scenario !in setOf("editor", "same", "distinct", "weekly", "weekly-same", "dated", "discard", "interrupted", "edges")) {
                    throw UsageError("Unknown clock probe case.")
                }
                AlarmAction.Probe(run, LocalTime.parse(time), label, "--skip-ui" in options, scenario)
            }
            else -> throw UsageError("Use clock-alarms count or probe|recover with --run.")
        }
    }

    /**
     * `results`: with `--from`, only `--into` files, at least one; else the series by `--series <name>=<folders>`, each name
     * once and one of [SeriesName]'s, and `--offers`. A series left out is the writer's refusal, which names it.
     */
    private fun results(options: Map<String, String>, series: List<String>, into: List<String>): Command.Results {
        val from = options["--from"]
        if (from != null) {
            if (series.isNotEmpty() || options["--offers"] != null || options["--accept-builds"] != null) {
                throw UsageError("results --from <results.json> writes that file's blocks: give only --into <file>.")
            }
            if (into.isEmpty()) throw UsageError("results --from <results.json> writes its blocks into files: give --into <file>.")
            return Command.Results(into = into, from = from)
        }
        val named = series.map { argument ->
            val word = argument.substringBefore('=')
            val name = SeriesName.of(word)
                ?: throw UsageError("--series takes <name>=<folder>[+<folder>...], with a name of ${SeriesName.entries.joinToString { it.wire }}, not $argument.")
            if (!argument.contains('=')) throw UsageError("--series $word needs its folders: $word=<folder>[+<folder>...].")
            name to series(argument.substringAfter('='))
        }
        named.groupingBy { it.first }.eachCount().entries.firstOrNull { it.value > 1 }?.let { throw UsageError("--series ${it.key.wire} is given twice.") }
        val offers = options["--offers"] ?: throw UsageError("results needs --offers <folder> of scripts\\eval.ps1 offers.")
        val decision = options["--accept-builds"]?.let { text ->
            BuildDecision.parse(text) ?: throw UsageError(
                "--accept-builds takes <ledger id>[=<series>,...], each series once and one of ${SeriesName.entries.joinToString { it.wire }}, not $text.",
            )
        }
        return Command.Results(named.toMap(), offers, decision, into)
    }

    /** `--since`'s ISO-8601 instant, such as `2026-12-07T10:00:00Z` (plan 8I, Task 6). */
    private fun instant(argument: String): Instant = try {
        Instant.parse(argument)
    } catch (e: DateTimeParseException) {
        throw UsageError("--since takes an ISO-8601 instant, such as 2026-12-07T10:00:00Z, not $argument.")
    }

    /** The folders of one series as the command line names them, joined by `+` (plan 8I, change 13). */
    private fun series(argument: String): List<String> {
        val folders = argument.split('+')
        if (folders.any { it.isBlank() }) throw UsageError("A series is a results folder or folders joined by +, not $argument.")
        return folders
    }
}
