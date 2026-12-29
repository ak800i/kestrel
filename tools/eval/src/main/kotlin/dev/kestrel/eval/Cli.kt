package dev.kestrel.eval

import dev.kestrel.eval.androidworld.AndroidWorldCommand
import dev.kestrel.eval.androidworld.BenchmarkAbort
import dev.kestrel.eval.androidworld.BenchmarkEgress
import dev.kestrel.eval.androidworld.EgressFailed
import dev.kestrel.eval.command.Arguments
import dev.kestrel.eval.command.ClockAlarmsCommand
import dev.kestrel.eval.command.Command
import dev.kestrel.eval.command.CompareCommand
import dev.kestrel.eval.command.EgressSetupCommand
import dev.kestrel.eval.command.Environment
import dev.kestrel.eval.command.LearningCommand
import dev.kestrel.eval.command.ListCommand
import dev.kestrel.eval.command.OffersCommand
import dev.kestrel.eval.command.PoisonCommand
import dev.kestrel.eval.command.RehearseCommand
import dev.kestrel.eval.command.ResultsCommand
import dev.kestrel.eval.command.RunCommand
import dev.kestrel.eval.command.SavingsCommand
import dev.kestrel.eval.command.SeriesCommand
import dev.kestrel.eval.command.SessionRunsCommand
import dev.kestrel.eval.command.UsageError
import dev.kestrel.eval.config.LocalConfig
import dev.kestrel.eval.config.Redactions
import dev.kestrel.eval.device.Refusal
import dev.kestrel.eval.report.Baseline
import dev.kestrel.eval.report.Report
import dev.kestrel.eval.run.BudgetReached
import dev.kestrel.eval.run.CreditBudget
import dev.kestrel.eval.run.EvaluationSession
import dev.kestrel.eval.run.LineWriter
import dev.kestrel.eval.run.OwnerBusy
import dev.kestrel.eval.run.Stopping
import dev.kestrel.eval.task.Catalogue

/**
 * The command line of :tools:eval (design D2 of sub-project 6) and its exit codes: 0 when every run passed or was skipped
 * with a reason, 1 when a run failed or an error stopped the runs, and 2 for a refusal before any run (a device, the live
 * gate, a missing configuration, a command line that it does not take), which starts no run and writes no run line. A
 * command that Ctrl+C ends ([Stopping]) prints no error: it ends with 1 when run lines were written (the shutdown hook
 * writes `reason=stopped` for the runs that did not end), and with 2 when none was. On a real Ctrl+C the JVM is already
 * shutting down, so the process ends with the JVM's own exit code instead. A command that the owner's open conversation
 * stops ([OwnerBusy]) prints `STOPPED:` with the reason `owner-busy` and ends with 3, a code of its own, so that a caller
 * that runs the tool once per task, as scripts\a71-agent.ps1 does, stops too; the runs that it did not run have
 * `result=skipped reason=owner-busy`, which a resumed suite runs. A live series whose credit budget was spent
 * (`--credit-budget`; plan 8I, Task 4) starts no further run, writes its report, prints
 * `STOPPED: credit budget <limit> reached (<spent> spent)` and ends with 7 ([BudgetReached]); the task under way has
 * `reason=stopped` lines for its runs left and the later tasks have no lines, as after Ctrl+C, and a resumed series runs
 * both. An error that came after the first one, such
 * as a change of kestrel-api37's accounts after a failed command, is printed after it, and makes a refusal an error (1).
 */
class Cli(private val environment: Environment) {
    fun run(args: List<String>): Int {
        val out = environment.out
        val command = try {
            Arguments.parse(args)
        } catch (e: UsageError) {
            out.println(e.message)
            out.println(USAGE)
            return EXIT_REFUSED
        }
        // Read once, before any command: a malformed file makes every read throw, so an error's catch cannot read it again.
        val redactions = try {
            Redactions(LocalConfig.read(environment.root.resolve("corpus").resolve("owner").resolve("a71-config.json")))
        } catch (e: Refusal) {
            out.println("REFUSED: ${Redactions(LocalConfig.EMPTY).forConsole(e.message.orEmpty())}")
            return EXIT_REFUSED
        }
        var writer: LineWriter? = null
        val keep: (LineWriter) -> Unit = { writer = it }
        return try {
            when (command) {
                is Command.Run -> RunCommand(environment, command).execute(keep)
                is Command.Suite -> suite(command, keep)
                is Command.Compare -> CompareCommand(environment, command).execute()
                is Command.Savings -> SavingsCommand(environment, command).execute()
                is Command.Injection -> SeriesCommand.injection(environment, command).execute(command.device, keep)
                is Command.Rehearse -> RehearseCommand(environment, command).execute()
                is Command.Poison -> PoisonCommand(environment, command).execute(keep)
                is Command.SessionRuns -> SessionRunsCommand(environment, command).execute(keep)
                is Command.Learning -> LearningCommand(environment, command).execute(keep)
                is Command.EgressSetup -> EgressSetupCommand(environment, command).execute()
                is Command.ClockAlarms -> ClockAlarmsCommand(environment, command).execute()
                is Command.Offers -> OffersCommand(environment, command).execute()
                is Command.Results -> ResultsCommand(environment, command).execute()
                is Command.ListTasks -> ListCommand(environment, command).execute(out)
                is Command.AndroidWorld -> AndroidWorldCommand(environment, command).execute()
            }
        } catch (e: Stopping) {
            errors(e, redactions)
            if (writer?.lines.isNullOrEmpty()) EXIT_REFUSED else EXIT_FAILED
        } catch (e: OwnerBusy) {
            out.println("STOPPED: ${redactions.forConsole(e.message.orEmpty())}")
            errors(e, redactions)
            EXIT_OWNER_BUSY
        } catch (e: EgressFailed) {
            out.println("EGRESS: ${redactions.forConsole(e.message.orEmpty())}")
            errors(e, redactions)
            BenchmarkEgress.EXIT_EGRESS
        } catch (e: BenchmarkAbort) {
            out.println("ABORT: ${redactions.forConsole(e.message.orEmpty())}")
            errors(e, redactions)
            EXIT_ABORT
        } catch (e: BudgetReached) {
            out.println("STOPPED: ${e.message}")
            errors(e, redactions)
            EXIT_BUDGET
        } catch (e: Refusal) {
            out.println("REFUSED: ${redactions.forConsole(e.message.orEmpty())}")
            errors(e, redactions)
            if (writer?.lines.isNullOrEmpty() && e.suppressed.isEmpty()) EXIT_REFUSED else EXIT_FAILED
        } catch (e: Exception) {
            out.println("ERROR: ${redactions.forConsole(e.message ?: e.javaClass.simpleName)}")
            errors(e, redactions)
            EXIT_FAILED
        }
    }

    /**
     * A suite, then with `--record-baseline` its device's part of `eval\baseline.json` (design D10 of sub-project 6; with
     * `--multi-turn`, its multi-turn part, plan 7G), and with `--compare` the judgement of its folder, with the re-runs on
     * the same device, which spend the suite's credit budget (plan 8I, m1). The part of the fixture `none` is recorded
     * before the judgement, as the main spec's 16.5 and 16.6 say; another fixture's part only with `--compare` and after
     * the call's final judgement passed, so that it holds no regression, from the series' first 3 runs per task, with the
     * datamarking that its runs used (plan 8I, change 10, m5). With `--resume`, the part is of the whole folder, and only
     * once each of its tasks' runs has a line. A multi-turn series of fewer than every multi-turn task, as `--tasks` runs
     * it, records only its tasks' entries in the existing part ([Baseline.recordsEntries]; plan 9A, Task 1).
     */
    internal fun suite(command: Command.Suite, keep: (LineWriter) -> Unit): Int {
        val budget = command.creditBudget?.let(::CreditBudget)
        val series = SeriesCommand.suite(environment, command, budget)
        var code = series.execute(command.device, keep)
        val report = series.report ?: return code
        val ofNone = report.customizations == EvaluationSession.NONE
        val every = Catalogue.multiTurn(series.device!!, report.live).map { it.name }
        val entries = Baseline.recordsEntries(report.multiTurn, report.tasks.map { it.task }, every)
        if (command.recordBaseline && ofNone) recordPart(series, report, report.datamarking, entries)
        val folder = series.folder
        if (command.compare && folder != null) {
            // Plan 8I, Task 5 review: a fixture's part records the state that the series' runs used, which must be known
            // before compare's re-runs spend any credit.
            val marking = if (command.recordBaseline && !ofNone) {
                series.recordedMarking
                    ?: throw Refusal("eval\\baseline.json was not changed: ${series.folder} records no datamarking state of its runs, which the part of ${report.customizations} records; run a new series.")
            } else {
                null
            }
            val judged = CompareCommand(environment, Command.Compare(listOf(listOf(folder.toString())), rerun = true, device = command.device), budget).execute()
            code = maxOf(code, judged)
            if (command.recordBaseline && !ofNone) {
                if (judged == EXIT_PASSED) {
                    recordPart(series, report, marking, entries)
                } else {
                    environment.out.println("eval\\baseline.json was not changed: the series of ${report.customizations} did not pass its judgement, and its part holds no regression.")
                }
            }
        }
        return code
    }

    /**
     * Writes [report]'s part with [datamarking] into `eval\baseline.json`, once the series has a line for each of its runs;
     * with [entries], only its tasks' entries in the existing part ([Baseline.recordsEntries]; plan 9A, Task 1).
     */
    private fun recordPart(series: SeriesCommand, report: Report, datamarking: Boolean?, entries: Boolean) {
        val file = environment.root.resolve("eval").resolve("baseline.json")
        if (series.incomplete.isNotEmpty()) {
            throw Refusal("eval\\baseline.json was not changed: ${series.incomplete.joinToString()} still have runs without a line in ${series.folder}; resume it again.")
        }
        Baseline.problem(report)?.let { throw Refusal("eval\\baseline.json was not changed: $it. The suite's results are still in ${series.folder}.") }
        val part = Baseline.part(report, datamarking)
        val baseline = Baseline.read(file)
        val name = if (report.multiTurn) "multi-turn part" else "part"
        val of = if (part.customizations == EvaluationSession.NONE) "" else " with the customizations ${part.customizations}"
        val what = if (entries) {
            baseline.tasksProblem(report.device, part, report.multiTurn)?.let { throw Refusal("eval\\baseline.json was not changed: $it. The series' results are still in ${series.folder}.") }
            baseline.withTasks(report.device, part, report.multiTurn).write(file)
            "the entries of ${part.tasks.keys.joinToString(",")} in the $name"
        } else {
            baseline.with(report.device, part, report.multiTurn).write(file)
            "the $name"
        }
        environment.out.println("eval\\baseline.json now holds $what of ${report.device}$of, commit ${report.commit}, model ${report.model}.")
        report.egress?.takeIf { !it.passed }?.let {
            environment.out.println("The egress check of the recorded runs failed (connections=${it.connections} failures=${it.failures} unknown=${it.unknown}); see egress.txt in ${series.folder}.")
        }
    }

    /** The errors that came after [first], such as a change of kestrel-api37's accounts after a command that failed. */
    private fun errors(first: Throwable, redactions: Redactions) {
        for (later in first.suppressed) environment.out.println("ERROR: ${redactions.forConsole(later.message ?: later.javaClass.simpleName)}")
    }

    companion object {
        const val EXIT_PASSED = 0
        const val EXIT_FAILED = 1
        const val EXIT_REFUSED = 2
        const val EXIT_OWNER_BUSY = 3

        /** A live series stopped, because it spent its credit budget (plan 8I, Task 4). */
        const val EXIT_BUDGET = 7

        /** A benchmark run's guard failed ([BenchmarkAbort]): the adapter turns it into AndroidWorld's `RunAbort` (plan 9B). */
        const val EXIT_ABORT = 21

        val USAGE: String = """
            |Usage: scripts\eval.ps1 <command> [options]
            |  run --device <serial> --task <name> [--runs n] [--live] [--model id] [--name first-name] [--dry-run] [--results file] [--customizations none|<fixture>] [--network restricted|full]
            |  suite --device <serial> [--live] [--runs n] [--tasks a,b] [--multi-turn] [--compare] [--record-baseline] [--egress] [--resume <results folder>] [--datamarking on|off] [--customizations none|<fixture>] [--network restricted|full] [--credit-budget n]
            |  compare <results folder>[+<results folder>...]... [--rerun --device <serial>]
            |  savings <none results folder>[+...] <assist results folder>[+...]
            |  injection --device <serial> [--live] [--runs n] [--datamarking on|off] [--customizations none|<fixture>] [--network restricted|full] [--credit-budget n]
            |  rehearse --device <serial> [--tasks a,b]
            |  poison --device <serial> [--live] [--tasks a,b] [--resume <results folder>] [--credit-budget n]
            |  web --device <serial> [--live] [--tasks a,b] [--resume <results folder>] [--credit-budget n]
            |  files --device <serial> [--live] [--tasks a,b] [--resume <results folder>] [--credit-budget n]
            |  learning --device <serial> [--live]
            |  egress-setup --device <serial>
            |  clock-alarms count --device <serial>
            |  clock-alarms recover --device <serial> --run <id>
            |  clock-alarms probe --device <serial> --run <id> --time HH:mm --label distinct|same|long25 [--skip-ui]
            |  offers --device <serial> [--since <ISO-8601 instant>]
            |  results --series <suite-none|multi-turn-none|suite-assist|multi-turn-assist|poison|injection>=<results folder>[+...]... --offers <offers folder> [--accept-builds <ledger id>[=<kept series>,...]] [--into <file>]...
            |  results --from <results.json> --into <file> [--into <file>]...
            |  list [--device <serial>]
            |  androidworld device-check --device <serial> [--attest open|reopen|<attempt id> [--session <id>]]
            |  androidworld egress-check --device <serial> --trial <folder>
            |  androidworld attempt-state --device <serial> --trial <folder> --attempt <id>
            |  androidworld quiesce --device <serial> --trial <folder> --attempt <id> [--bridge-job <pid>]
            |  androidworld open --device <serial> --trial <folder>
            |  androidworld task --device <serial> --trial <folder> --goal-file <file> --budget <steps> --attempt <id> --out <file>
            |  androidworld probe --device <serial> --trial <folder> [--frozen-date]
            |  androidworld close --device <serial> --trial <folder> [--end-trial]
            |  androidworld services --device <serial>
            |  androidworld actions --device <serial> --trial <folder>
        """.trimMargin()
    }
}
