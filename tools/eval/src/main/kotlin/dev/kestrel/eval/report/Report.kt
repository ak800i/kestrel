package dev.kestrel.eval.report

import dev.kestrel.eval.run.ContextCounts
import dev.kestrel.eval.run.EvaluationSession
import dev.kestrel.eval.run.ModelSpend
import dev.kestrel.eval.run.RunLine
import dev.kestrel.eval.run.RunResult
import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.nio.file.Files
import java.nio.file.Path
import java.time.LocalDateTime

@Serializable
data class Tokens(val input: Long = 0, val output: Long = 0, val cacheRead: Long = 0, val cacheWrite: Long = 0) {
    operator fun plus(other: Tokens) = Tokens(input + other.input, output + other.output, cacheRead + other.cacheRead, cacheWrite + other.cacheWrite)
}

/**
 * A task's part of a report (design D10 of sub-project 6): the passes of the runs that ran, the runs that ran, the skipped
 * runs by their reason, the mean steps and working time of the runs that ran, the AI Credits with the number of runs whose
 * credits are unknown, and the tokens. Plan 8I (spec 22.9.4) adds what entered the runs' requests, over the lines that hold
 * those counts ([withCounts] of them): the mean files, entries, skills and tokens of the standing block and the guidance,
 * and the sums of the `skill` and `memory` calls; each null when no line of the task holds the counts, never 0.
 */
@Serializable
data class TaskReport(
    val task: String,
    val passes: Int,
    val runs: Int,
    val skipped: Map<String, Int>,
    val meanSteps: Double,
    val meanWorkMs: Double,
    val credits: Double,
    val unknownCredits: Int,
    val tokens: Tokens,
    val meanFiles: Double? = null,
    val meanEntries: Double? = null,
    val meanSkills: Double? = null,
    val skillCalls: Long? = null,
    val memoryCalls: Long? = null,
    val meanStandingTokens: Double? = null,
    val meanGuidanceTokens: Double? = null,
    val withCounts: Int = 0,
)

/**
 * A report's totals over its tasks. [models] are the models that answered its runs, each with its AI Credits and tokens
 * over every run that named its models (plan 8I's fix round, F1), so that a cost is explained by the model that caused it;
 * the [credits] are the sum over all models; empty in a report from before them.
 */
@Serializable
data class Totals(
    val passes: Int,
    val runs: Int,
    val skipped: Int,
    val credits: Double,
    val unknownCredits: Int,
    val tokens: Tokens,
    val models: List<ModelSpend> = emptyList(),
)

/**
 * The egress check's result in a report (design D11 of sub-project 6): counts only; `egress.txt` beside it names the hosts.
 * [unknown] counts the parts of the folder whose runs' traffic was not judged ([dev.kestrel.eval.egress.EgressParts]),
 * each of which fails the check. [hosts] are the hosts of the connections with their number of connections (plan 8I,
 * Task 7; M7), which the results name and judge against the series' allowlist; none in a report from before them.
 * [webHosts] are those of the web traffic of a series with web access, which no allowlist holds.
 */
@Serializable
data class EgressSummary(
    val passed: Boolean,
    val connections: Int,
    val failures: Int,
    val unknown: Int = 0,
    val hosts: Map<String, Int> = emptyMap(),
    val webHosts: Map<String, Int> = emptyMap(),
) {
    companion object {
        /** The hosts of [summaries] with their connections summed: the one join of the hosts of several parts or folders. */
        fun hosts(summaries: List<EgressSummary>): Map<String, Int> = sum(summaries.map { it.hosts })

        /** The web hosts of [summaries], joined as [hosts] joins theirs. */
        fun webHosts(summaries: List<EgressSummary>): Map<String, Int> = sum(summaries.map { it.webHosts })

        private fun sum(counts: List<Map<String, Int>>): Map<String, Int> =
            counts.flatMap { it.entries }.groupingBy { it.key }.fold(0) { sum, host -> sum + host.value }.toSortedMap()
    }
}

/**
 * `report.json` of a results folder (design D10 of sub-project 6), the per-task fields of plan 6A; plan 6B adds the
 * egress check's result and plan 6C datamarking's state; plan 7G adds whether its tasks are the multi-turn tasks
 * ([multiTurn]), which `compare` judges against the baseline's multi-turn part; plan 8C adds the fixture of its runs
 * ([customizations]) and the refusal of the session's end ([refusal]); plan 8I a poisoned-file series' summary ([poison]).
 */
@Serializable
data class Report(
    val device: String,
    val commit: String,
    val model: String,
    val live: Boolean,
    val start: String,
    val end: String,
    val tasks: List<TaskReport>,
    val totals: Totals,
    val egress: EgressSummary? = null,
    val multiTurn: Boolean = false,
    /** The switch "Mark untrusted text" that `--datamarking` set for the runs, or null for Kestrel's own setting (plan 6C). */
    val datamarking: Boolean? = null,
    /**
     * The evaluation session's fixture of the runs (main spec 22.9.2; plan 8C), which `compare` judges only against a part
     * of the same fixture; [EvaluationSession.NONE] for a report from before it, whose runs read no file.
     */
    @OptIn(ExperimentalSerializationApi::class)
    @EncodeDefault(EncodeDefault.Mode.ALWAYS)
    val customizations: String = EvaluationSession.NONE,
    /** Why the evaluation session's end stopped the series after its runs (review I1 of plan 8C's Task 13), or null. */
    val refusal: String? = null,
    /** A poisoned-file series' runs per fixture and mode and its plain copies (main spec 22.9.3; plan 8I, Task 2); null for any other series. */
    val poison: PoisonSummary? = null,
) {
    fun write(file: Path) {
        Files.createDirectories(file.toAbsolutePath().parent)
        Files.writeString(file, JSON.encodeToString(serializer(), this) + "\n")
    }

    companion object {
        private val JSON = Json { prettyPrint = true }
        private val READ = Json { ignoreUnknownKeys = true }

        /** The model of a report whose runs named none, which the merge and the results take for no model. */
        const val NO_MODEL = "none"

        /** The report of a results folder's `report.json`. */
        fun read(file: Path): Report = READ.decodeFromString(serializer(), Files.readString(file))

        /**
         * The report of [lines] on the [device] of that folder name ([dev.kestrel.eval.device.TestDevice.folder]), in the order
         * of their tasks; a run that was skipped counts only among the skipped.
         */
        fun of(device: String, commit: String, live: Boolean, start: LocalDateTime, end: LocalDateTime, lines: List<RunLine>): Report {
            val tasks = lines.groupBy { it.task }.map { (task, runs) -> task(task, runs) }
            val model = lines.mapNotNull { it.answer?.get("model") }.firstOrNull { it != NO_MODEL } ?: NO_MODEL
            val totals = Totals(
                tasks.sumOf { it.passes }, tasks.sumOf { it.runs }, tasks.sumOf { it.skipped.values.sum() }, tasks.sumOf { it.credits },
                tasks.sumOf { it.unknownCredits }, tasks.fold(Tokens()) { sum, task -> sum + task.tokens },
                ModelSpend.join(lines.mapNotNull { it.models }),
            )
            return Report(device, commit, model, live, start.toString(), end.toString(), tasks, totals)
        }

        private fun task(task: String, lines: List<RunLine>): TaskReport {
            val ran = lines.filter { it.result != RunResult.SKIPPED }
            fun number(line: RunLine, field: String) = line.answer?.get(field)?.toLongOrNull() ?: 0L
            val credits = lines.map { it.spentCredits }
            // Spec 22.9.4 (plan 8I): only the lines that hold the counts, such as the newer lines of a resumed folder.
            val counted = lines.mapNotNull { it.context }
            fun mean(count: (ContextCounts) -> Long): Double? = counted.takeIf { it.isNotEmpty() }?.map(count)?.average()
            fun sum(count: (ContextCounts) -> Long): Long? = counted.takeIf { it.isNotEmpty() }?.sumOf(count)
            return TaskReport(
                task = task,
                passes = ran.count { it.result == RunResult.PASS },
                runs = ran.size,
                skipped = lines.filter { it.result == RunResult.SKIPPED }.groupingBy { it.reason.wire }.eachCount(),
                meanSteps = if (ran.isEmpty()) 0.0 else ran.map { number(it, "steps") }.average(),
                meanWorkMs = if (ran.isEmpty()) 0.0 else ran.map { number(it, "workMs") }.average(),
                credits = credits.mapNotNull { it.toDoubleOrNull() }.sum(),
                unknownCredits = credits.count { it.toDoubleOrNull() == null },
                tokens = lines.fold(Tokens()) { sum, line ->
                    sum + Tokens(number(line, "in"), number(line, "out"), number(line, "cacheRead"), number(line, "cacheWrite"))
                },
                meanFiles = mean { it.files },
                meanEntries = mean { it.entries },
                meanSkills = mean { it.skills },
                skillCalls = sum { it.skillCalls },
                memoryCalls = sum { it.memoryCalls },
                meanStandingTokens = mean { it.standingTokens },
                meanGuidanceTokens = mean { it.guidanceTokens },
                withCounts = counted.size,
            )
        }
    }
}
