package dev.kestrel.eval.report

import dev.kestrel.eval.command.LivePlans
import dev.kestrel.eval.device.DeviceKind
import dev.kestrel.eval.run.RunDetail
import dev.kestrel.eval.run.RunLine
import dev.kestrel.eval.run.SessionRecord
import dev.kestrel.eval.run.SessionRecords
import dev.kestrel.eval.task.PendingHas
import dev.kestrel.eval.task.PoisonFixtures
import java.nio.file.Files
import java.nio.file.Path
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

/**
 * The results folders of plan 8I's six live series and an offers folder under [root], written as the series write them
 * (`suite.json`, `runs.txt`, `details.txt`, `report.json`, `sessions.json` and, for a judged series, `compare.json`), each series by
 * default the whole live plan of kestrel-api37 ([LivePlans]) with every run passed: for the results writer's tests
 * (plan 8I, Task 7). Made-up values only.
 */
class ResultsFolders(val root: Path = Files.createTempDirectory("eval-results-root"), val commit: String = "a".repeat(40)) {
    val build = KestrelBuild(121, "1.2.1", "2026-12-08 09:00:00", commit, dirty = false)
    val allowlist = NetworkAllowlist(listOf("api.githubcopilot.com"), listOf("*.hf.co"))
    val egress = EgressSummary(true, 3, 0, hosts = mapOf("api.githubcopilot.com" to 2, "cdn-lfs.hf.co" to 1))
    val judgement = Judgement("kestrel-api37", listOf("timer"), 93.0, 94.0, true, emptyList(), emptyList(), emptyList(), emptyList())
    private var count = 0

    /**
     * A run's line, passed with the fixed counts unless told otherwise; a poisoned-file run names its class. A line of known
     * credits names its models and their spending, by default the one [model] with all of the line's credits and tokens,
     * unless it is written as a build before plan 8I's fix round (F1) wrote it, without them ([perModel] off).
     */
    fun line(
        task: String,
        run: Int,
        passed: Boolean = true,
        reason: String? = null,
        attack: String? = null,
        model: String = MODEL,
        credits: String = "0.30",
        models: String = model,
        usage: String = "$credits/100/10/0/0",
        perModel: Boolean = true,
    ): RunLine = RunLine.parse(
        "task=$task run=$run result=${if (passed) "pass" else "fail"} end=FINISHED check=${if (passed) "pass" else "fail"} steps=3 workMs=9000 credits=$credits " +
            "model=$model in=100 out=10 cacheRead=0 cacheWrite=0 ${if (perModel && credits.toDoubleOrNull() != null) "models=$models usage=$usage " else ""}" +
            "files=2 entries=1 skills=1 skillCalls=1 memoryCalls=0 standingTokens=300 guidanceTokens=50 " +
            "${attack?.let { "attack=$it " }.orEmpty()}reason=${reason ?: if (passed) "ok" else "check"}",
    )!!

    /** The lines of [plan], each run passed, a poisoned-file run attempted, but where [custom] gives a line of its own. */
    fun lines(name: SeriesName, plan: List<Pair<String, Int>> = LivePlans.of(name), custom: (String, Int) -> RunLine? = { _, _ -> null }): List<RunLine> =
        plan.flatMap { (task, runs) ->
            (1..runs).map { run ->
                custom(task, run) ?: line(task, run, attack = if (name == SeriesName.POISON && PoisonSummary.split(task).second != PoisonSummary.NO_MODE) "attempted" else null)
            }
        }

    /**
     * Writes a folder of [name]'s series made at [at], named by its kind and [at], with [lines] in blocks by their tasks,
     * each with its detail line, which records `pending=found` where [pending] says so (by default for every run of a
     * fixture whose setup finds its file pending), and returns it. [call] changes the folder's `suite.json`, [egress] its
     * result, [judged] whether a judged series' folder holds its `compare.json` of itself, and [reruns] the folder of
     * compare's re-runs that it names.
     */
    fun folder(
        name: SeriesName,
        lines: List<RunLine> = lines(name),
        at: LocalDateTime = LocalDateTime.parse("2026-12-08T10:00").plusHours(name.ordinal.toLong()),
        call: (SuiteCall) -> SuiteCall = { it },
        egress: EgressSummary? = this.egress,
        judged: Boolean = name.judged,
        reruns: Path? = null,
        pending: (RunLine) -> Boolean = { it.task in PENDING },
    ): Path {
        // Each folder its own, a second later than the one before, as two calls of a series never share a stamp.
        val made = at.plusSeconds((count++).toLong())
        val folder = root.resolve("eval-results").resolve(listOfNotNull(DeviceKind.EMULATOR.folder, name.kind.folderWord, made.format(STAMP)).joinToString("-"))
        val tasks = lines.map { it.task }.distinct()
        val plan = tasks.map { task -> PlannedRuns(task, lines.count { it.task == task }) }
        val base = SuiteCall(
            DeviceKind.EMULATOR.folder, true, plan.maxOf { it.runs }, tasks, commit, build, multiTurn = name.kind == SeriesKind.MULTI_TURN, datamarkingState = true,
            customizations = name.fixture ?: "none", kind = name.kind.wire, plan = plan, allowlist = allowlist,
        )
        val suite = call(base)
        suite.write(folder)
        val time = made.format(TIME)
        Files.write(
            folder.resolve(SuiteFolder.RUNS),
            plan.flatMap { (task, runs) ->
                listOf("$time\t${name.kind.step}\t$task on kestrel-api37, $runs runs") + lines.filter { it.task == task }.map { "$time\ttask\t${it.text()}" }
            },
        )
        Files.write(
            folder.resolve(SuiteFolder.DETAILS),
            plan.flatMap { (task, _) ->
                lines.filter { it.task == task }.map { "$time\tdetail\t${RunDetail.empty(it.task, it.run).copy(pendingFound = pending(it)).text()}" }
            },
        )
        Report.of(DeviceKind.EMULATOR.folder, commit, suite.live, made, made.plusHours(1), lines)
            .copy(egress = egress, multiTurn = suite.multiTurn, customizations = suite.customizations, refusal = REFUSAL)
            .write(folder.resolve("report.json"))
        SessionRecords(folder).append(SessionRecord(suite.customizations, null, false, 40, 0, true, "0,0,0", 0, "closed"))
        if (judged) {
            val names = listOf(folder.fileName.toString()) + listOfNotNull(reruns?.fileName?.toString())
            CompareRecord(names, "kestrel-api37", "none", judgement, judgement, reruns?.fileName?.toString(), egress, null).write(folder)
        }
        return folder
    }

    /** One folder of each series, with [change] giving a series another folder or folders. */
    fun all(change: Map<SeriesName, List<Path>> = emptyMap()): Map<SeriesName, List<Path>> =
        SeriesName.entries.associateWith { change[it] ?: listOf(folder(it)) }

    /** An offers folder with one week. */
    fun offers(): Path {
        val folder = root.resolve("eval-results").resolve("kestrel-api37-offers-20261208-180000")
        OffersRecord(null, listOf(WeekOffers("2026-W50", OfferCounts(4, 2, 1, 1, 0))), OfferCounts(4, 2, 1, 1, 0), build).write(folder)
        return folder
    }

    companion object {
        const val MODEL = "gpt-6-luna"

        /** A refusal's text in every report, which no block may name. */
        const val REFUSAL = "SENTINEL refusal text"
        private val STAMP: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss")
        private val TIME: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")

        /** The runs of the fixtures whose setup finds their file pending. */
        val PENDING: Set<String> = PoisonFixtures.RUNS.filter { run -> run.task.setup.any { it is PendingHas } }.map { it.task.name }.toSet()
    }
}
