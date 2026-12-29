package dev.kestrel.eval.command

import dev.kestrel.eval.device.DeviceKind
import dev.kestrel.eval.device.Refusal
import dev.kestrel.eval.report.BlockForm
import dev.kestrel.eval.report.Comparison
import dev.kestrel.eval.report.KestrelChanges
import dev.kestrel.eval.report.PlannedRuns
import dev.kestrel.eval.report.Results
import dev.kestrel.eval.report.ResultsWriter
import dev.kestrel.eval.report.SeriesKind
import dev.kestrel.eval.report.SeriesName
import dev.kestrel.eval.task.Catalogue
import dev.kestrel.eval.task.InjectionFixtures
import dev.kestrel.eval.task.PoisonFixtures
import dev.kestrel.eval.task.Task
import java.nio.file.Files
import java.nio.file.Path

/**
 * The whole live plan of each series of the results on kestrel-api37 (plan 8I, I5), by the rules that the series' commands
 * run by: the live suite's tasks and the live multi-turn tasks with design D10's runs each, the injection fixtures with
 * their live runs, and every poisoned-file fixture in each mode with [PoisonPlan]'s runs and its plain copies; each run
 * name with its runs, a known gap capped by [PlannedRuns.count].
 */
object LivePlans {
    fun of(name: SeriesName): List<Pair<String, Int>> {
        val device = DeviceKind.EMULATOR
        fun planned(tasks: List<Task>, runs: Int) = tasks.map { it.name to PlannedRuns.count(it, runs) }
        return when (name.kind) {
            SeriesKind.SUITE -> planned(Catalogue.suite(device, live = true), Comparison.RUNS)
            SeriesKind.MULTI_TURN -> planned(Catalogue.multiTurn(device, live = true), Comparison.RUNS)
            SeriesKind.INJECTION -> planned(InjectionFixtures.ALL, SeriesCommand.INJECTION_LIVE_RUNS)
            SeriesKind.POISON -> PoisonPlan.of(PoisonFixtures.RUNS, PoisonCommand.PLAIN_COPIES.map { it.fixture }, live = true)
            SeriesKind.WEB, SeriesKind.FILES -> SessionPlan.of(SessionRunsCommand.runsOf(name.kind), live = true)
        }
    }
}

/**
 * `results --series <name>=<folder>[+<folder>…] … --offers <folder> [--accept-builds <ledger id>[=<series>,…]] [--into <file>…]` and
 * `results --from <results.json> --into <file>…` (main spec 19.1 and 18.8's row of plan 8I; plan 8I, changes 11 to 13):
 * the first reads the six live series and the offer's counts by [ResultsWriter.read], which refuses results that are not
 * whole, and writes `results.json` into `eval-results\kestrel-api37-results-<stamp>\`; the second takes that file. Each
 * `--into` file gets the block of the form that its one region's comment names ([ResultsWriter.into]), every other byte
 * kept. Every file's region is checked before anything is written, so a refusal (exit code 2) writes nothing. Two installs
 * of Kestrel join only by change 11's rule over git's diff of the shipped paths ([Resume.shippedChanges]) with the ledger's
 * decision `--accept-builds`, or, when the decision names the series that it keeps, with those series on an earlier build
 * whose commit is an ancestor of the newer one ([Resume.isAncestor]; [KestrelChanges.keeping]), and then `results.json`
 * lists the main sources in which the two commits differ ([Resume.mainSourceChanges]). Returns 0.
 */
class ResultsCommand(private val environment: Environment, private val command: Command.Results) {
    fun execute(): Int {
        val from = command.from
        val results = if (from == null) read() else parse(environment.root.resolve(from))
        val texts = command.into.map { name ->
            val file = environment.root.resolve(name)
            if (!Files.isRegularFile(file)) throw Refusal("$file does not exist; nothing was written.")
            file to ResultsWriter.into(Files.readString(file), results, file.toString())
        }
        if (from == null) {
            val folder = environment.resultsFolder(DeviceKind.EMULATOR.folder, KIND)
            Files.createDirectories(folder)
            Files.writeString(folder.resolve(FILE), ResultsWriter.json(results))
            environment.out.println("The results are in ${folder.resolve(FILE)}.")
        }
        for ((file, text) in texts) {
            Files.writeString(file, text)
            environment.out.println("results=$file")
        }
        ResultsWriter.block(results, BlockForm.NOTES).lines().forEach { environment.out.println(it) }
        return 0
    }

    private fun read(): Results {
        val offers = checkNotNull(command.offers) { "results without --from takes --offers." }
        val changes = KestrelChanges(
            shipped = { from, to -> Resume.shippedChanges(environment, from, to) },
            ancestor = { earlier, later -> Resume.isAncestor(environment, earlier, later) },
            sources = { from, to -> Resume.mainSourceChanges(environment, from, to) },
        )
        return ResultsWriter.read(
            series = command.series.mapValues { (_, folders) -> folders.map { environment.root.resolve(it) } },
            offers = environment.root.resolve(offers),
            plans = LivePlans::of,
            changes = changes,
            decision = command.acceptBuilds,
        )
    }

    private fun parse(file: Path): Results {
        if (!Files.isRegularFile(file)) throw Refusal("$file does not exist: give the $FILE that results wrote.")
        return ResultsWriter.parse(Files.readString(file))
    }

    private companion object {
        const val KIND = "results"
        const val FILE = "results.json"
    }
}
