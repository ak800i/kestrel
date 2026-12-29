package dev.kestrel.eval.report

import dev.kestrel.eval.device.Refusal
import dev.kestrel.eval.hook.HookAnswer
import dev.kestrel.eval.run.EvaluationSession
import dev.kestrel.eval.run.Reason
import dev.kestrel.eval.run.RunDetail
import dev.kestrel.eval.run.RunLine
import dev.kestrel.eval.run.SeriesNetwork
import dev.kestrel.eval.task.Catalogue
import dev.kestrel.eval.task.Task
import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

/**
 * The kinds of series that a results folder holds (plan 8I, Task 2), by their fixed [wire] word in `suite.json`, the
 * [folderWord] of their folder's name, `eval-results\<device>[-<folderWord>]-<yyyyMMdd-HHmmss>\`
 * (`dev.kestrel.eval.command.Environment.resultsFolder`), and the [step] of the block line before each task's runs in
 * `runs.txt`: a suite and its multi-turn tasks (plan 7G) write `suite`, which a71-agent.ps1 reads, the injection fixtures
 * `injection`, the poisoned-file fixtures `poison`, the web tasks (web research plan) `web` and the file tasks
 * (D56) `files`.
 */
enum class SeriesKind(val wire: String, val folderWord: String?, val step: String) {
    SUITE("suite", null, "suite"),
    MULTI_TURN("multi-turn", "multi-turn", "suite"),
    INJECTION("injection", "injection", "injection"),
    POISON("poison", "poison", "poison"),
    WEB("web", "web", "web"),
    FILES("files", "files", "files"),
    ;

    companion object {
        fun of(wire: String): SeriesKind = entries.firstOrNull { it.wire == wire } ?: throw IllegalArgumentException("No series is of the kind $wire.")

        /** The kind that a folder's [name] gives by its word, for a folder whose `suite.json` is from before its kind (m10). */
        fun ofFolder(name: String): SeriesKind =
            entries.firstOrNull { kind -> kind.folderWord?.let { Regex(".*-${Regex.escape(it)}-\\d{8}-\\d{6}").matches(name) } == true } ?: SUITE

        /** The steps of the block lines that the readers of a series' folder take. */
        val STEPS: Set<String> = entries.map { it.step }.toSet()
    }
}

/**
 * A task's or a poisoned-file run's planned runs in a series (plan 8I, Task 2): [runs] of [task], which a task that is a
 * known gap caps ([count]).
 */
@Serializable
data class PlannedRuns(val task: String, val runs: Int) {
    companion object {
        /**
         * How many runs of [task] a call of [runs] runs, the one cap of a known gap: it runs at most its [Task.runsAtMost],
         * and [warn] is told so when that is fewer than [runs].
         */
        fun count(task: Task, runs: Int, warn: (String) -> Unit = {}): Int {
            val count = task.runsAtMost?.let { minOf(it, runs) } ?: runs
            warnCapped(task, count, runs, warn)
            return count
        }

        /** Tells [warn] when [task], a known gap, runs [count] times, fewer than the [runs] that its call asked for: the one warning of the cap. */
        fun warnCapped(task: Task, count: Int, runs: Int, warn: (String) -> Unit) {
            if (count < runs) warn("Task ${task.name} is a known gap of v1, for ${task.gap}: it runs ${if (count == 1) "once" else "$count times"}.")
        }

        /** The plan of a series from before its plan was recorded: each of its [tasks] with its [runs], capped as [count] caps it. */
        fun of(tasks: List<String>, runs: Int): List<PlannedRuns> = tasks.map { name -> PlannedRuns(name, Catalogue.find(name)?.let { count(it, runs) } ?: runs) }
    }
}

/**
 * The hosts of Kestrel's network allowlist, as the hook `network-allowlist` answers them (`hosts=` and `modelHosts=`, each
 * a list joined by commas): the one reading of that answer, which the egress check judges by and `suite.json` records.
 */
@Serializable
data class NetworkAllowlist(val hosts: List<String>, val modelHosts: List<String>) {
    companion object {
        fun of(answer: HookAnswer): NetworkAllowlist = NetworkAllowlist(names(answer["hosts"]), names(answer["modelHosts"]))

        /** The names of a list of the answer, which are joined by commas, or `none`. */
        fun names(field: String?): List<String> = field.orEmpty().split(',').map { it.trim() }.filter { it.isNotEmpty() && it != "none" }
    }
}

/**
 * What a series was asked for, in its folder's `suite.json`, which `--resume` compares with its own call, and the Kestrel
 * build that ran it. Plan 8I adds the series' [kind] and its [plan], each run name with its number of runs, and the hosts of
 * the allowlist that the egress check judged by ([allowlist]); a `suite.json` from before them reads its kind from its
 * folder's name ([SeriesKind.ofFolder]) and its plan from its tasks and runs ([PlannedRuns.of]).
 */
@Serializable
data class SuiteCall(
    val device: String,
    val live: Boolean,
    val runs: Int,
    val tasks: List<String>,
    val commit: String,
    val kestrel: KestrelBuild? = null,
    /**
     * The evaluation's kept set, Kestrel's seven data-tool permissions and its notification access, by their IDs, with each
     * one's state when the live series began (plan 6B-basefix); null without a model.
     */
    val permissions: Map<String, Boolean>? = null,
    /** Whether the folder holds the multi-turn tasks (`suite --multi-turn`, plan 7G); false for a folder from before them. */
    val multiTurn: Boolean = false,
    /** The switch "Mark untrusted text" that `--datamarking` set for the runs, or null for Kestrel's own setting (plan 6C). */
    val datamarking: Boolean? = null,
    /**
     * The state of the switch that the runs used, as Kestrel answered it before them in every call that made runs (plan 8I,
     * Task 5 review): a fixture's part of the baseline records it, and only folders of one state join or compare their
     * savings; null for a folder from before it, or whose earlier runs' state is not known.
     */
    val datamarkingState: Boolean? = null,
    /**
     * The evaluation session's fixture of the runs (main spec 22.9.2; plan 8C), written also when it is none;
     * [EvaluationSession.NONE] for a folder from before it, whose runs read no file.
     */
    @OptIn(ExperimentalSerializationApi::class)
    @EncodeDefault(EncodeDefault.Mode.ALWAYS)
    val customizations: String = EvaluationSession.NONE,
    /** What the series' rounds may reach on the network (web research plan, decision 8); a folder from before it ran Restricted. */
    val network: SeriesNetwork = SeriesNetwork.RESTRICTED,
    /** The series' kind, a [SeriesKind]'s word. */
    @OptIn(ExperimentalSerializationApi::class)
    @EncodeDefault(EncodeDefault.Mode.ALWAYS)
    val kind: String = (if (multiTurn) SeriesKind.MULTI_TURN else SeriesKind.SUITE).wire,
    /** The series' run names, in their order, each with the number of runs that the series runs of it. */
    val plan: List<PlannedRuns>,
    /** The allowlist that the series' egress check judged by, as Kestrel answered it at the capture's start; null without a capture. */
    val allowlist: NetworkAllowlist? = null,
) {
    init {
        require((SeriesKind.of(kind) == SeriesKind.MULTI_TURN) == multiTurn) { "A series of the kind $kind is ${if (multiTurn) "" else "not "}of the multi-turn tasks." }
    }

    val series: SeriesKind get() = SeriesKind.of(kind)

    fun write(folder: Path) {
        Files.createDirectories(folder)
        Files.writeString(folder.resolve(FILE), JSON.encodeToString(serializer(), this) + "\n")
    }

    companion object {
        private const val FILE = "suite.json"
        private val JSON = Json { prettyPrint = true }

        /**
         * The call of [folder], or null for a folder without one, such as a suite's from before `--resume`. A `suite.json`
         * from before the series' plan gives it by [PlannedRuns.of], and one from before its kind by its folder's name.
         */
        fun read(folder: Path): SuiteCall? {
            val file = folder.resolve(FILE).takeIf { Files.isRegularFile(it) } ?: return null
            val fields = JSON.parseToJsonElement(Files.readString(file)).jsonObject
            val planned = if ("plan" in fields) fields else JsonObject(fields + ("plan" to JSON.encodeToJsonElement(PLAN, legacyPlan(fields))))
            val call = JSON.decodeFromJsonElement(serializer(), planned)
            return if ("kind" in fields) call else call.copy(kind = SeriesKind.ofFolder(folder.fileName.toString()).wire)
        }

        private val PLAN = ListSerializer(PlannedRuns.serializer())

        private fun legacyPlan(fields: JsonObject): List<PlannedRuns> =
            PlannedRuns.of(JSON.decodeFromJsonElement(ListSerializer(String.serializer()), fields.getValue("tasks")), fields.getValue("runs").jsonPrimitive.int)
    }
}

/** A run's line in runs.txt: the file's [text], the [line] read from it, and the run's line in details.txt ([detail]), if any. */
data class RunEntry(val text: String, val line: RunLine, val detail: String? = null)

/**
 * A task's part of runs.txt: its line "<task> on <device>, <n> runs" ([header]) and the run lines after it. [done] counts
 * its runs from the first on that have a line of a reason that ended ([Reason.ended]: not `reason=stopped` nor
 * `reason=owner-busy`), up to the first run without one.
 */
data class TaskBlock(val task: String, val count: Int, val header: String, val runs: List<RunEntry>) {
    private fun ended(run: Int) = runs.any { it.line.run == run && it.line.reason.ended }

    val done: Int = (1..count).takeWhile { ended(it) }.size
    val complete: Boolean get() = done == count

    /** Whether the runs after [done] have no line that ended, so that they can run on from [done] + 1. */
    val cutShort: Boolean get() = done in 1 until count && (done + 1..count).none { ended(it) }

    /** The block with only the first line that ended of each of its runs 1 to [done]. */
    fun kept(): TaskBlock = copy(runs = (1..done).map { run -> runs.first { it.line.run == run && it.line.reason.ended } })
}

/** What a resume does: it keeps the lines of [kept], and runs each task of [runs] from its run on, in that order. */
data class Resumption(val kept: List<TaskBlock>, val runs: List<Pair<String, Int>>)

/**
 * A results folder of a series that `--resume` continues: its runs.txt in its tasks' blocks, each after its block line of
 * its series' step ([SeriesKind.step]), and what it says of its series. A folder from before `suite.json` gives its device
 * by its name, its runs by its blocks, and whether it was live by its runs' model (the scripted model's IDs begin with
 * "scripted").
 */
class SuiteFolder private constructor(val path: Path, private val text: List<String>, val blocks: List<TaskBlock>) {
    private val name = NAME.matchEntire(path.fileName.toString())

    val call: SuiteCall? = SuiteCall.read(path)

    /** The evaluation session's fixture of the folder's runs: its call's, and none for a folder from before `suite.json`, whose runs read no file. */
    val customizations: String get() = call?.customizations ?: EvaluationSession.NONE

    /** The device of the folder's name (`a71` or `kestrel-api37`); null for another name, such as an injection series'. */
    val device: String? get() = name?.groupValues?.get(1)

    /** The time of the folder's name, `yyyyMMdd-HHmmss`. */
    val stamp: String? get() = name?.groupValues?.get(2)

    /** The time of runs.txt's first line, which was the suite's start. */
    val start: LocalDateTime? = text.firstOrNull()?.substringBefore('\t')?.let { runCatching { LocalDateTime.parse(it, TIME) }.getOrNull() }

    /** The models that the runs named, without `none`. */
    val models: Set<String> = blocks.flatMap { block -> block.runs.mapNotNull { it.line.answer?.get("model") } }.filter { it != "none" }.toSet()

    val live: Boolean? get() = when {
        models.isEmpty() -> null
        else -> models.none { it.startsWith("scripted") }
    }

    val runs: Int? get() = blocks.maxOfOrNull { it.count }

    /**
     * What a resume of the suite's [tasks] (each with its number of runs now) does: a task whose block is complete with
     * that number keeps its lines; the folder's last block, when it was cut short, runs on from its first run without a
     * line, first; every other task runs whole, in the suite's order, and its earlier lines are dropped. Without
     * [sameCommit], when HEAD differs from the folder's commit in paths that change no run of Kestrel, the cut-short
     * block runs whole too, because it is usually the task whose failure the tool was just fixed for.
     */
    fun resume(tasks: List<Pair<String, Int>>, sameCommit: Boolean = true): Resumption {
        val counts = tasks.toMap()
        val complete = blocks.filter { it.complete && counts[it.task] == it.count }.distinctBy { it.task }
        val last = blocks.lastOrNull()?.takeIf { sameCommit && it.cutShort && counts[it.task] == it.count && blocks.count { block -> block.task == it.task } == 1 }
        val whole = tasks.filter { (task, _) -> complete.none { it.task == task } && last?.task != task }.map { it.first to 1 }
        return Resumption(complete.map { it.kept() } + listOfNotNull(last?.kept()), listOfNotNull(last?.let { it.task to it.done + 1 }) + whole)
    }

    /**
     * Writes runs.txt with [kept]'s lines only, after a copy of it as it was, `runs-before-resume-<stamp>.txt`, and
     * details.txt, when the folder has one, with only the kept runs' detail lines, after a copy `details-before-resume-<stamp>.txt`,
     * so that details.txt keeps one detail line for each run line.
     */
    fun rewrite(kept: List<TaskBlock>, stamp: String) {
        val file = path.resolve(RUNS)
        Files.copy(file, path.resolve("$BEFORE_RESUME$stamp.txt"), StandardCopyOption.REPLACE_EXISTING)
        write(file, kept.flatMap { block -> listOf(block.header) + block.runs.map { it.text } })
        val details = path.resolve(DETAILS)
        if (!Files.isRegularFile(details)) return
        Files.copy(details, path.resolve("details-before-resume-$stamp.txt"), StandardCopyOption.REPLACE_EXISTING)
        write(details, kept.flatMap { block -> block.runs.mapNotNull { it.detail } })
    }

    companion object {
        const val RUNS = "runs.txt"

        /** The start of the name of runs.txt's copy that each --resume makes before it rewrites it, `<it><stamp>.txt`. */
        private const val BEFORE_RESUME = "runs-before-resume-"

        /**
         * The run lines that a --resume dropped from runs.txt in the folder at [path] (plan 8I, Task 7 recheck): in each
         * copy `runs-before-resume-<stamp>.txt`, in their order, every run line that the next file, the next copy or runs.txt
         * itself, does not hold verbatim, as a resume copies the lines that it keeps, so that each line counts once. The
         * runs that they name were paid for, such as a cut-short task's runs that ran whole again, or a run's stopped line.
         */
        fun droppedByResumes(path: Path): List<RunLine> {
            val copies = Files.list(path).use { files ->
                files.filter { it.fileName.toString().let { name -> name.startsWith(BEFORE_RESUME) && name.endsWith(".txt") } }.sorted().toList()
            }
            // A Path is an Iterable of its names, so runs.txt joins the copies as a list of one.
            val texts = (copies + listOf(path.resolve(RUNS))).map { file -> Files.readAllLines(file, Charsets.UTF_8).filter { it.isNotBlank() } }
            return texts.zipWithNext().flatMap { (before, after) -> notKept(before, after) }.mapNotNull(::runLine)
        }

        /** The lines of [before] that [after] does not hold, each line of [after] standing for one equal line of [before]. */
        private fun notKept(before: List<String>, after: List<String>): List<String> {
            val left = after.groupingBy { it }.eachCount().toMutableMap()
            return before.filter { raw ->
                val count = left[raw] ?: 0
                if (count > 0) left[raw] = count - 1
                count == 0
            }
        }

        /** The run line of runs.txt's [raw] line `<time>\ttask\t<line>`, or null for any other line. */
        private fun runLine(raw: String): RunLine? = raw.split('\t', limit = 3).takeIf { it.size == 3 && it[1] == TASK }?.let { RunLine.parse(it[2]) }

        private const val TASK = "task"

        /** The runs' detail lines (plan 6B-basefix), one for each run line of runs.txt, which --resume rewrites with it. */
        const val DETAILS = "details.txt"
        private val NAME = Regex("(a71|kestrel-api37)-(\\d{8}-\\d{6})")
        private val HEADER = Regex("(\\S+) on .+, (\\d+) runs")
        private val TIME: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")

        fun read(path: Path): SuiteFolder {
            val file = path.resolve(RUNS)
            if (!Files.isRegularFile(file)) throw Refusal("$path has no runs.txt, so it is no results folder of a suite.")
            val text = Files.readAllLines(file, Charsets.UTF_8).filter { it.isNotBlank() }
            val details = details(path.resolve(DETAILS))
            // A run's lines pair in their order: its n-th run line in runs.txt with its n-th detail line in details.txt.
            val seen = mutableMapOf<Pair<String, Int>, Int>()
            val blocks = mutableListOf<TaskBlock>()
            for (raw in text) {
                val parts = raw.split('\t', limit = 3)
                if (parts.size < 3) continue
                when (parts[1]) {
                    in SeriesKind.STEPS -> HEADER.matchEntire(parts[2])?.let { blocks.add(TaskBlock(it.groupValues[1], it.groupValues[2].toInt(), raw, emptyList())) }
                    TASK -> {
                        val line = RunLine.parse(parts[2]) ?: continue
                        val run = line.task to line.run
                        val ordinal = seen.getOrDefault(run, 0).also { seen[run] = it + 1 }
                        val at = blocks.indexOfLast { it.task == line.task }
                        if (at >= 0) blocks[at] = blocks[at].copy(runs = blocks[at].runs + RunEntry(raw, line, details[run]?.getOrNull(ordinal)))
                    }
                }
            }
            return SuiteFolder(path, text, blocks)
        }

        /** The detail lines of [file] by the task and the run that they name, each run's in their order; none without a file. */
        private fun details(file: Path): Map<Pair<String, Int>, List<String>> {
            if (!Files.isRegularFile(file)) return emptyMap()
            return Files.readAllLines(file, Charsets.UTF_8).mapNotNull { raw ->
                val parts = raw.split('\t', limit = 3)
                RunDetail.runOf(parts.last())?.takeIf { parts.size == 3 && parts[1] == "detail" }?.let { it to raw }
            }.groupBy({ it.first }, { it.second })
        }

        /** Keeps the first [count] lines of [file], dropping those that came after them. */
        fun truncate(file: Path, count: Int) = write(file, Files.readAllLines(file, Charsets.UTF_8).take(count))

        fun lines(file: Path): Int = if (Files.isRegularFile(file)) Files.readAllLines(file, Charsets.UTF_8).size else 0

        private fun write(file: Path, lines: List<String>) {
            val temporary = file.resolveSibling("${file.fileName}.new")
            Files.writeString(temporary, lines.joinToString("") { "$it\n" }, Charsets.UTF_8)
            Files.move(temporary, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        }
    }
}

/** git's reflog of HEAD, `git log -g --format=%H%x09%gd --date=format-local:%Y%m%d-%H%M%S HEAD`, newest first. */
object Reflog {
    val COMMAND = listOf("log", "-g", "--format=%H%x09%gd", "--date=format-local:%Y%m%d-%H%M%S", "HEAD")

    /** The commit that HEAD was at, at [stamp] (`yyyyMMdd-HHmmss`), or null when the reflog does not reach back so far. */
    fun headAt(log: String, stamp: String): String? = log.lines().mapNotNull { ENTRY.matchEntire(it.trim()) }
        .firstOrNull { it.groupValues[2] <= stamp }?.groupValues?.get(1)

    private val ENTRY = Regex("([0-9a-f]{40})\\tHEAD@\\{(\\d{8}-\\d{6})\\}")
}
