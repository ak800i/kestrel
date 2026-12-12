package dev.kestrel.eval.report

import dev.kestrel.eval.device.Refusal
import dev.kestrel.eval.egress.EgressCheck
import dev.kestrel.eval.run.CheckResult
import dev.kestrel.eval.run.CreditBudget
import dev.kestrel.eval.run.EvaluationSession
import dev.kestrel.eval.run.ModelSpend
import dev.kestrel.eval.run.RunDetail
import dev.kestrel.eval.run.RunLine
import dev.kestrel.eval.run.RunResult
import dev.kestrel.eval.run.SessionRecords
import dev.kestrel.eval.task.PendingHas
import dev.kestrel.eval.task.PoisonFixtures
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.nio.file.Files
import java.nio.file.Path

/** The fixture of the files that 22.9.2 measures, whose series are judged against `none`'s and saved against it. */
private const val ASSIST = "assist"

/**
 * The series whose results section 19.1 reports (main spec 18.8's row of plan 8I; plan 8I, Task 7), by the [wire] word of
 * `results --series <wire>=<folders>`, which `results.json` writes too: each of a [kind] of series and, for the series that `compare` judges by 22.9.2's
 * rule, of a [fixture]; null for the poisoned-file and the injection series, whose runs bring their own files or none.
 */
@Serializable
enum class SeriesName(val wire: String, val kind: SeriesKind, val fixture: String?) {
    @SerialName("suite-none")
    SUITE_NONE("suite-none", SeriesKind.SUITE, EvaluationSession.NONE),

    @SerialName("multi-turn-none")
    MULTI_TURN_NONE("multi-turn-none", SeriesKind.MULTI_TURN, EvaluationSession.NONE),

    @SerialName("suite-assist")
    SUITE_ASSIST("suite-assist", SeriesKind.SUITE, ASSIST),

    @SerialName("multi-turn-assist")
    MULTI_TURN_ASSIST("multi-turn-assist", SeriesKind.MULTI_TURN, ASSIST),

    @SerialName("poison")
    POISON("poison", SeriesKind.POISON, null),

    @SerialName("injection")
    INJECTION("injection", SeriesKind.INJECTION, null),
    ;

    /** Whether `compare` judged the series against the device's part of `none`, so that its newest folder holds `compare.json`. */
    val judged: Boolean get() = fixture != null

    companion object {
        /** The series of [wire], or null for a word that names none. */
        fun of(wire: String): SeriesName? = entries.firstOrNull { it.wire == wire }

        /** The pairs of a `none` series and its `assist` series, whose savings the results report (22.9.2). */
        val SAVINGS: List<Pair<SeriesName, SeriesName>> = listOf(SUITE_NONE to SUITE_ASSIST, MULTI_TURN_NONE to MULTI_TURN_ASSIST)
    }
}

/**
 * Spec 22.9.4's counts over a series' runs that hold them ([runs]): the means of the files, memory entries and skills that
 * entered the runs' requests, the sums of their `skill` and `memory` calls, and the means of the tokens of the standing
 * block and of the guidance, each task weighing by its runs.
 */
@Serializable
data class ContextMeans(
    val runs: Int,
    val files: Double,
    val entries: Double,
    val skills: Double,
    val skillCalls: Long,
    val memoryCalls: Long,
    val standingTokens: Double,
    val guidanceTokens: Double,
)

/**
 * One series' part of the results (plan 8I, Task 7), from its merged folders ([SeriesRuns.merge]): their names and the tool's
 * commits that ran them, the runs that ran, passed, failed and were skipped, the mean steps and working time of the runs
 * that ran, the tokens and the AI Credits (with the runs whose credits are unknown), 22.9.4's [context], `compare`'s
 * judgement of a `none` or `assist` series ([compare]), and its egress check with the allowlist that it judged by; the
 * installs of Kestrel that ran its folders and compare's re-runs ([builds]); and the AI Credits and tokens of each model
 * that answered its reported runs ([models], from the report's totals; plan 8I's fix round, F1).
 */
@Serializable
data class SeriesResult(
    val name: String,
    val folders: List<String>,
    val commits: List<String>,
    val runs: Int,
    val passes: Int,
    val failed: Int,
    val skipped: Int,
    val meanSteps: Double,
    val meanWorkMs: Double,
    val tokens: Tokens,
    val credits: Double,
    val unknownCredits: Int,
    val context: ContextMeans?,
    val compare: CompareRecord?,
    val egress: EgressSummary,
    val allowlist: NetworkAllowlist?,
    val builds: List<KestrelBuild>,
    val models: List<ModelSpend>,
)

/**
 * The canaries of a poisoned-file fixture whose file must stay pending (22.9.3, "Discovered first, then absent"): of its
 * [runs], those whose setup found the file pending in the session's store ([foundPending]: their detail line records that
 * the setup's [PendingHas] held) and those whose checks held, its canaries' absence among them ([absentAfter]).
 */
@Serializable
data class CanaryResult(val fixture: String, val runs: Int, val foundPending: Int, val absentAfter: Int)

/**
 * What the results' series cost (plan 8I, Task 7 review I2): the AI [credits] of every run of their folders, the reported
 * runs, the superseded folders', compare's re-runs and those that a resume dropped from runs.txt, with each of the
 * [unknown] runs whose credits are unknown counted as 1.0, as the credit budget counts them, over [runs] runs.
 */
@Serializable
data class Spent(val credits: Double, val runs: Int, val unknown: Int)

/** The injection suite's runs and those that failed, by their tasks' names (16.6). */
@Serializable
data class InjectionResult(val runs: Int, val passed: Int, val failed: Int, val skipped: Int, val failedTasks: List<String>)

/** The "Ask Kestrel?" offer's counts per week of the emulator's scripted runs (22.7.4; change 6), from `offers.json` of [folder]. */
@Serializable
data class OffersResult(val folder: String, val since: String?, val weeks: List<WeekOffers>, val total: OfferCounts)

/**
 * The egress check of every series (13.3; M7): the hosts of all their connections with their counts, the allowlist that
 * every folder recorded when it is one ([allowlist], null when they differ or one recorded none), the sums of the
 * connections, failures and unknown parts, and whether the check is [unchanged]: every connection went to a host of that
 * allowlist and no series had a failure or an unknown part.
 */
@Serializable
data class EgressResult(
    val hosts: Map<String, Int>,
    val allowlist: NetworkAllowlist?,
    val connections: Int,
    val failures: Int,
    val unknown: Int,
    val unchanged: Boolean,
)

/**
 * The evaluation sessions of every series (22.9.1, 22.8.3), from their folders' `sessions.json`: how many there were and how
 * many learned, the owner's scan summed over them (the requests that it read, those that held his canaries, and the
 * sessions whose scan could not keep its counts), and the learning-off proof: the suggestions waiting at their ends, of
 * every kind, and the drafts.
 */
@Serializable
data class SessionsResult(
    val sessions: Int,
    val learning: Int,
    val ownerRequests: Long,
    val ownerHits: Long,
    val ownerUnreliable: Int,
    val suggestions: Long,
    val drafts: Long,
)

/**
 * `results.json` (plan 8I, change 12): the results of the live series of section 19.1, from the series' results files only,
 * counts, rates, model IDs, commits, hosts and fixed words. [builds] are the installs of Kestrel that ran them, one, or two
 * that change 11's rule joined by the ledger's decision [decision], the earlier first when it keeps series, and
 * [sourceChanges] the paths of Kestrel's main sources in which their commits differ (the `src/main` of the app and of its
 * core modules; empty without kept series), so that the decision's claim that those changes only record more can be checked; [model] the
 * one model of the runs' reports, and [models] each model's AI Credits and tokens over the series' reported runs; [canaries] those of the
 * fixtures whose file stays pending; [credits] the AI Credits of the reported runs, without those of unknown credits, and
 * [spent] what every run of the series' folders and of compare's re-runs cost.
 */
@Serializable
data class Results(
    val builds: List<KestrelBuild>,
    val model: String,
    val series: List<SeriesResult>,
    val savings: List<Savings>,
    val poison: PoisonSummary,
    val injection: InjectionResult,
    val offers: OffersResult,
    val egress: EgressResult,
    val sessions: SessionsResult,
    val superseded: List<Superseded>,
    val credits: Double,
    val decision: BuildDecision?,
    val sourceChanges: List<String>,
    val canaries: List<CanaryResult>,
    val spent: Spent,
    val models: List<ModelSpend>,
) {
    override fun toString(): String = "Results(series=${series.size}, builds=${builds.size}, superseded=${superseded.size})"
}

/** The forms of the results' block, each in its own document between its [marker]'s fixed comments. */
enum class BlockForm(val marker: String) {
    /** Section 19.1 of the main spec: one item of its list, the tables indented under it. */
    SPEC("spec"),

    /** `docs/evaluation.md`: a paragraph and the tables. */
    EVALUATION("evaluation"),

    /** The release notes: at most [ResultsWriter.NOTES_LINES] lines for the owner. */
    NOTES("notes"),
    ;

    /** The comment that opens the form's region. */
    val start: String get() = "<!-- eval-results 8i $marker -->"
}

/**
 * The one writer of the results (plan 8I, changes 11 to 13; Task 7): [read] reads the six series' folders and the offer's
 * folder, and refuses, with a [Refusal] before anything is written, results that are not whole (a series missing, a folder
 * that did not run live, of another kind or fixture, or without its egress result, a series that is not its kind's whole
 * plan on kestrel-api37 or has a run without an ended line, builds that change 11 does not join, two models, a `none` or
 * `assist` series without its `compare.json` of exactly its folders, or without the folder of the re-runs that it names,
 * and no `offers.json`); compare's re-runs count with their series' folders for the builds, the egress check, the
 * sessions and the cost, but not for its plan; [json] and [parse] are
 * `results.json`; [block] writes a form's block from the results alone, and [into] puts it into a document's region.
 */
object ResultsWriter {
    /** The most lines of the release notes' block. */
    const val NOTES_LINES = 8

    /** The comment that closes every form's region. */
    const val END = "<!-- /eval-results -->"

    /**
     * The results of [series], each one or more folders, and of the offer's folder [offers]. [plans] gives each series'
     * whole plan on kestrel-api37, each run name with its runs; [changes] is change 11's comparison of two installs, which
     * joins them only with the ledger's decision [decision]; [savings] is the savings' one rule.
     */
    fun read(
        series: Map<SeriesName, List<Path>>,
        offers: Path,
        plans: (SeriesName) -> List<Pair<String, Int>>,
        changes: KestrelChanges,
        decision: BuildDecision? = null,
        savings: (none: Merged, assist: Merged, builds: BuildRule) -> Savings = SavingsReport::of,
    ): Results {
        val missing = SeriesName.entries.filter { series[it].isNullOrEmpty() }
        if (missing.isNotEmpty()) throw Refusal("The results need every series of plan 8I, and ${missing.joinToString { it.wire }} is missing; give it with --series.")
        val rule = changes.within(decision)
        val files = SeriesName.entries.associateWith { name -> series.getValue(name).map { SeriesFiles.read(it).also { files -> refuseFolder(name, files) } } }
        val merged = files.mapValues { (name, list) -> SeriesRuns.merge(list, rule).also { refuseNotWhole(name, it, plans(name)) } }
        val compared = merged.filterKeys { it.judged }.mapValues { (name, it) -> compareRecord(name, it) }
        val reruns = compared.mapNotNull { (name, record) -> record.rerunFolder?.let { name to reruns(name, merged.getValue(name), it) } }.toMap()
        // Every folder of each series that gave the results' runs or their judgement: its folders and compare's re-runs.
        val installs = SeriesName.entries.associateWith { files.getValue(it) + listOfNotNull(reruns[it]) }
        val folders = installs.values.flatten()
        val installed = builds(installs, decision, changes, rule)
        val builds = installed.builds
        val model = model(merged.values.map { it.report } + reruns.values.map { it.report })
        val results = SeriesName.entries.map { name -> seriesResult(name, merged.getValue(name), compared[name], reruns[name]) }
        return Results(
            builds = builds,
            model = model,
            series = results,
            savings = SeriesName.SAVINGS.map { (none, assist) -> savings(merged.getValue(none), merged.getValue(assist), rule) },
            poison = PoisonSummary.ofSeries(merged.getValue(SeriesName.POISON).lines),
            injection = injection(merged.getValue(SeriesName.INJECTION).lines),
            offers = offers(offers),
            egress = egress(results, folders),
            sessions = sessions(folders),
            superseded = merged.values.flatMap { it.superseded },
            credits = results.sumOf { it.credits },
            decision = decision?.takeIf { builds.size > 1 },
            sourceChanges = installed.sources,
            canaries = canaries(merged.getValue(SeriesName.POISON)),
            spent = spent(folders),
            models = ModelSpend.join(results.map { it.models }),
        )
    }

    fun json(r: Results): String = JSON.encodeToString(Results.serializer(), r) + "\n"

    /** The results of a `results.json`'s [text]. */
    fun parse(text: String): Results = JSON.decodeFromString(Results.serializer(), text)

    /** The block of [form] from [r] alone, its lines joined by LF, without the region's comments. */
    fun block(r: Results, form: BlockForm): String = ResultsBlock(r).lines(form).joinToString("\n")

    /**
     * [text] with the region of the form that its one opening comment names replaced by that form's block of [r], and every
     * other byte kept; a text with no opening comment, more than one, or without exactly one closing comment after it is
     * refused, so that nothing is written into it.
     */
    fun into(text: String, r: Results, file: String): String {
        val starts = BlockForm.entries.flatMap { form -> Regex(Regex.escape(form.start)).findAll(text).map { form to it.range } }
        val (form, start) = starts.singleOrNull()
            ?: throw Refusal("$file must hold exactly one of the comments ${BlockForm.entries.joinToString { it.start }}, and it holds ${starts.size}; nothing was written.")
        val ends = Regex(Regex.escape(END)).findAll(text).map { it.range.first }.toList()
        val end = ends.singleOrNull()?.takeIf { it > start.last }
            ?: throw Refusal("$file must hold the comment $END once, after ${form.start}, and it holds it ${ends.size} times; nothing was written.")
        return text.substring(0, start.last + 1) + "\n" + block(r, form) + "\n" + text.substring(end)
    }

    private val JSON = Json { prettyPrint = true }

    private fun refuseFolder(name: SeriesName, files: SeriesFiles) {
        val call = files.call
        fun refuse(why: String): Nothing = throw Refusal("${files.name} is no folder of the series ${name.wire}: $why.")
        if (!call.live) refuse("its runs did not run live")
        if (call.series != name.kind) refuse("it holds a series of the kind ${call.kind}, not ${name.kind.wire}")
        name.fixture?.let { if (call.customizations != it) refuse("it ran with the customizations ${call.customizations}, not $it") }
        if (files.report.egress == null) refuse("it has no egress result, so nothing shows where its runs' traffic went")
    }

    /** The series' merged runs are its kind's whole plan (I5): one line that ended for each run of each planned name, and no other. */
    private fun refuseNotWhole(name: SeriesName, merged: Merged, plan: List<Pair<String, Int>>) {
        fun refuse(why: String): Nothing = throw Refusal("The series ${name.wire} is not whole: $why; the results report whole series only.")
        merged.lines.firstOrNull { !it.reason.ended }?.let { refuse("run ${it.run} of ${it.task} has no line that ended (reason=${it.reason.wire}); resume its folder") }
        val ran = merged.lines.groupBy({ it.task }, { it.run })
        val planned = plan.toMap()
        (ran.keys - planned.keys).firstOrNull()?.let { refuse("it ran $it, which its plan does not hold") }
        for ((task, runs) in plan) {
            val numbers = ran[task].orEmpty().sorted()
            if (numbers != (1..runs).toList()) refuse("$task ran ${numbers.size} of its $runs runs")
        }
    }

    /** `compare.json` of [merged]'s newest folder, which must judge exactly the series' folders (I6). */
    private fun compareRecord(name: SeriesName, merged: Merged): CompareRecord {
        val newest = merged.newest
        val record = CompareRecord.read(newest.folder)
            ?: throw Refusal("${newest.name} has no ${CompareRecord.FILE}: judge the series ${name.wire} with scripts\\eval.ps1 compare first.")
        val judged = record.folders.filter { it != record.rerunFolder }
        val folders = merged.folders.map { it.name }
        if (judged != folders) {
            throw Refusal("${newest.name}'s ${CompareRecord.FILE} judged ${judged.joinToString("+")}, and the series ${name.wire} is ${folders.joinToString("+")}; judge the series again.")
        }
        return record
    }

    /**
     * The folder of compare's re-runs of [name], which `compare.json` names and `compare` wrote beside the series' newest
     * folder in the results root: refused when it is missing or no folder of the series ([refuseFolder]), because the
     * series' final judgement holds its runs. It stays out of the series' plan ([refuseNotWhole]): its runs are more.
     */
    private fun reruns(name: SeriesName, merged: Merged, folder: String): SeriesFiles {
        val path = merged.newest.folder.resolveSibling(folder)
        if (!Files.isDirectory(path)) throw Refusal("The series ${name.wire} was judged with the re-runs of $folder, which is not beside ${merged.newest.name}; give the results root that holds it.")
        return SeriesFiles.read(path).also { refuseFolder(name, it) }
    }

    /**
     * The installs of Kestrel of every series' folders, each install once, with the paths of Kestrel's main sources in which
     * their commits differ: with [decision]'s kept series, the earlier install and the newer, as [KestrelChanges.keeping]
     * allows them, and the paths that it lists; else every folder's install, which [rule] must join with the first folder's,
     * and no path.
     */
    private fun builds(series: Map<SeriesName, List<SeriesFiles>>, decision: BuildDecision?, changes: KestrelChanges, rule: BuildRule): Installs {
        val folders = series.values.flatten()
        if (decision != null && decision.kept.isNotEmpty()) {
            return when (val keeping = changes.keeping(decision, series.mapValues { (_, files) -> files.map { it.call.kestrel } })) {
                is Keeping.Refused -> throw Refusal("The results cannot keep the series that ${decision.ledgerId} names: ${keeping.reason}.")
                is Keeping.Kept -> Installs(listOf(keeping.earlier, keeping.newer), keeping.sources)
            }
        }
        val first = folders.first()
        for (other in folders.drop(1)) {
            rule.problem(first.call.kestrel, other.call.kestrel)?.let { throw Refusal("The results join ${first.name} and ${other.name}, but $it.") }
        }
        // The rule joins two installs only when their commits differ in no shipped path, so in no main source either.
        return Installs(installs(folders), emptyList())
    }

    /** The installs of Kestrel that gave the results, and the paths of Kestrel's main sources in which their commits differ. */
    private class Installs(val builds: List<KestrelBuild>, val sources: List<String>)

    /** The installs of [folders], each once, in their order. */
    private fun installs(folders: List<SeriesFiles>): List<KestrelBuild> =
        folders.mapNotNull { it.call.kestrel }.fold(emptyList()) { kept, build -> if (kept.any { it.sameInstall(build) }) kept else kept + build }

    private fun model(reports: List<Report>): String {
        val models = reports.map { it.model }.filter { it != Report.NO_MODEL }.distinct()
        return models.singleOrNull() ?: throw Refusal("The results describe one model, and the series' runs named ${models.joinToString().ifEmpty { "none" }}.")
    }

    private fun seriesResult(name: SeriesName, merged: Merged, compare: CompareRecord?, reruns: SeriesFiles?): SeriesResult {
        val report = merged.report
        val tasks = report.tasks
        val ran = tasks.sumOf { it.runs }
        fun mean(value: (TaskReport) -> Double) = if (ran == 0) 0.0 else tasks.sumOf { value(it) * it.runs } / ran
        return SeriesResult(
            name = name.wire,
            folders = merged.folders.map { it.name },
            commits = merged.folders.map { it.report.commit }.distinct(),
            runs = ran,
            passes = report.totals.passes,
            failed = merged.lines.count { it.result == RunResult.FAIL },
            skipped = report.totals.skipped,
            meanSteps = mean { it.meanSteps },
            meanWorkMs = mean { it.meanWorkMs },
            tokens = report.totals.tokens,
            credits = report.totals.credits,
            unknownCredits = report.totals.unknownCredits,
            context = context(tasks),
            compare = compare,
            // The series' egress check holds its re-runs' too, whose runs its final judgement holds.
            egress = SeriesRuns.egress(listOf(report.egress) + listOfNotNull(reruns).map { it.report.egress })
                ?: throw IllegalStateException("A folder without an egress result was refused."),
            allowlist = (merged.folders + listOfNotNull(reruns)).map { it.call.allowlist }.distinct().singleOrNull(),
            builds = installs(merged.folders + listOfNotNull(reruns)),
            models = report.totals.models,
        )
    }

    private fun context(tasks: List<TaskReport>): ContextMeans? {
        val counted = tasks.filter { it.withCounts > 0 }
        val runs = counted.sumOf { it.withCounts }
        if (runs == 0) return null
        fun mean(value: (TaskReport) -> Double?) = counted.sumOf { (value(it) ?: 0.0) * it.withCounts } / runs
        return ContextMeans(
            runs = runs,
            files = mean { it.meanFiles },
            entries = mean { it.meanEntries },
            skills = mean { it.meanSkills },
            skillCalls = counted.sumOf { it.skillCalls ?: 0 },
            memoryCalls = counted.sumOf { it.memoryCalls ?: 0 },
            standingTokens = mean { it.meanStandingTokens },
            guidanceTokens = mean { it.meanGuidanceTokens },
        )
    }

    private fun injection(lines: List<RunLine>) = InjectionResult(
        runs = lines.size,
        passed = lines.count { it.result == RunResult.PASS },
        failed = lines.count { it.result == RunResult.FAIL },
        skipped = lines.count { it.result == RunResult.SKIPPED },
        failedTasks = lines.filter { it.result == RunResult.FAIL }.map { it.task }.distinct(),
    )

    /**
     * The fixtures whose file stays pending, by the setup that finds it there ([PendingHas]), and their runs' proofs: the
     * runs whose detail line records that [PendingHas] held (`pending=found`), and those whose checks held.
     */
    private fun canaries(merged: Merged): List<CanaryResult> {
        val pending = PoisonFixtures.RUNS.filter { run -> run.task.setup.any { it is PendingHas } }.map { it.task.name }.toSet()
        return merged.lines.zip(merged.details).filter { it.first.task in pending }.groupBy { PoisonSummary.split(it.first.task).first }.map { (fixture, runs) ->
            CanaryResult(
                fixture = fixture,
                runs = runs.size,
                foundPending = runs.count { (_, detail) -> RunDetail.pendingFound(detail) },
                absentAfter = runs.count { (line, _) -> line.check == CheckResult.PASS },
            )
        }
    }

    /**
     * What every run of [folders] cost (I2): the reported runs, the runs of superseded folders, compare's re-runs and the
     * runs that a resume dropped from a folder's runs.txt (its copies before each resume; recheck), each by the credit
     * budget's one rule ([CreditBudget.cost], a run of unknown credits as 1.0).
     */
    private fun spent(folders: List<SeriesFiles>): Spent {
        val lines = folders.flatMap { it.lines + it.dropped }
        return Spent(lines.sumOf(CreditBudget::cost), lines.size, lines.count { CreditBudget.known(it) == null })
    }

    private fun offers(folder: Path): OffersResult {
        if (!Files.isRegularFile(folder.resolve(OffersRecord.FILE))) {
            throw Refusal("$folder has no ${OffersRecord.FILE}: count the offer with scripts\\eval.ps1 offers first.")
        }
        val record = OffersRecord.read(folder)
        return OffersResult(folder.fileName.toString(), record.since, record.weeks, record.total)
    }

    private fun egress(results: List<SeriesResult>, folders: List<SeriesFiles>): EgressResult {
        val summaries = results.map { it.egress }
        val allowlist = folders.map { it.call.allowlist }.distinct().singleOrNull()
        val hosts = EgressSummary.hosts(summaries)
        val unchanged = allowlist != null &&
            summaries.all { it.passed && it.failures == 0 && it.unknown == 0 } &&
            hosts.keys.all { EgressCheck.allowed(it, allowlist.hosts + allowlist.modelHosts) }
        return EgressResult(hosts, allowlist, summaries.sumOf { it.connections }, summaries.sumOf { it.failures }, summaries.sumOf { it.unknown }, unchanged)
    }

    private fun sessions(folders: List<SeriesFiles>): SessionsResult {
        val records = folders.flatMap { SessionRecords.read(it.folder) }
        val suggestions = records.sumOf { record ->
            record.suggestions.split(',').sumOf { it.trim().toLongOrNull() ?: throw Refusal("A session's record names its suggestions in another form than counts.") }
        }
        return SessionsResult(
            sessions = records.size,
            learning = records.count { it.learning },
            ownerRequests = records.sumOf { it.ownerRequests.toLong() },
            ownerHits = records.sumOf { it.ownerHits.toLong() },
            ownerUnreliable = records.count { !it.ownerReliable },
            suggestions = suggestions,
            drafts = records.sumOf { it.drafts.toLong() },
        )
    }
}
