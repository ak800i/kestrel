package dev.kestrel.eval.report

import dev.kestrel.eval.run.EvaluationSession
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.nio.file.Files
import java.nio.file.Path

@Serializable
data class BaselineTask(val passes: Int, val runs: Int)

/**
 * A device's part of the baseline: the commit and the model of its live suite, each task that ran there, and the switch
 * "Mark untrusted text" of its runs, which `--record-baseline` sets off (plan 6C); null for a part from before plan 6C,
 * whose Kestrel had no datamarking. [customizations] is the evaluation session's fixture of its runs (plan 8C), which
 * `--record-baseline` keeps at [EvaluationSession.NONE], also for a part from before it.
 */
@Serializable
data class BaselinePart(
    val commit: String,
    val model: String,
    val tasks: Map<String, BaselineTask>,
    val datamarking: Boolean? = null,
    val customizations: String = EvaluationSession.NONE,
)

/**
 * `eval\baseline.json` (design D10 of sub-project 6): a part per device, each recorded with Kestrel's defaults but with
 * datamarking off (plan 6C), at its own commit, because the A71's part is recorded later than the emulator's; it holds
 * only counts, the model's ID, the commit and the datamarking. `suite --record-baseline` writes or replaces only its
 * device's part. The multi-turn tasks' parts ([multiTurn]; plan 7G, the main spec's 16.5) are kept apart, so that they
 * never mix with the suite's rates; `suite --multi-turn --record-baseline` writes or replaces only its device's
 * multi-turn part.
 */
@Serializable
data class Baseline(val devices: Map<String, BaselinePart> = emptyMap(), val multiTurn: Map<String, BaselinePart> = emptyMap()) {
    fun with(device: String, part: BaselinePart): Baseline = copy(devices = devices + (device to part))

    fun withMultiTurn(device: String, part: BaselinePart): Baseline = copy(multiTurn = multiTurn + (device to part))

    fun write(file: Path) {
        Files.createDirectories(file.toAbsolutePath().parent)
        Files.writeString(file, JSON.encodeToString(serializer(), this) + "\n")
    }

    companion object {
        private val JSON = Json { prettyPrint = true }

        /** The baseline of [file], or an empty one when there is none yet. */
        fun read(file: Path): Baseline = if (Files.isRegularFile(file)) JSON.decodeFromString(serializer(), Files.readString(file)) else Baseline()

        /** Why [report] cannot be a part, or null when it can: D10's part names the suite's 40-hex commit and its model. */
        fun problem(report: Report): String? = when {
            !COMMIT.matches(report.commit) -> "the suite's commit is ${report.commit}, not a commit of git"
            report.model == "none" -> "the suite's runs named no model"
            else -> null
        }

        /** A device's part from its live suite's [report]: each task that ran, with its passes and runs, and its datamarking. */
        fun part(report: Report): BaselinePart {
            problem(report)?.let { throw IllegalArgumentException(it) }
            return BaselinePart(
                report.commit, report.model, report.tasks.filter { it.runs > 0 }.associate { it.task to BaselineTask(it.passes, it.runs) }, report.datamarking,
                report.customizations,
            )
        }

        private val COMMIT = Regex("[0-9a-f]{40}")
    }
}
