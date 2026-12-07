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
 * "Mark untrusted text" of its runs, which `--record-baseline` sets off for the fixture `none` (plan 6C) and keeps as the
 * runs used it for another fixture (plan 8I, change 10); null for a part from before plan 6C, whose Kestrel had no
 * datamarking. [customizations] is the evaluation session's fixture of its runs (plan 8C), [EvaluationSession.NONE] for
 * a part from before it.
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
 * A fixture's parts of the baseline (plan 8I, change 10): its suite's part and its multi-turn tasks' part per device,
 * each recorded from a live series of the fixture that passed 22.9.2's rule, with the datamarking that its runs used.
 */
@Serializable
data class FixtureParts(val devices: Map<String, BaselinePart> = emptyMap(), val multiTurn: Map<String, BaselinePart> = emptyMap()) {
    fun with(device: String, part: BaselinePart, multiTurn: Boolean): FixtureParts =
        if (multiTurn) copy(multiTurn = this.multiTurn + (device to part)) else copy(devices = devices + (device to part))

    fun part(device: String, multiTurn: Boolean): BaselinePart? = (if (multiTurn) this.multiTurn else devices)[device]
}

/**
 * `eval\baseline.json` (design D10 of sub-project 6): a part per device, each recorded with Kestrel's defaults but with
 * datamarking off (plan 6C), at its own commit, because the A71's part is recorded later than the emulator's; it holds
 * only counts, the model's ID, the commit and the datamarking. `suite --record-baseline` writes or replaces only its
 * device's part. The multi-turn tasks' parts ([multiTurn]; plan 7G, the main spec's 16.5) are kept apart, so that they
 * never mix with the suite's rates; `suite --multi-turn --record-baseline` writes or replaces only its device's
 * multi-turn part. These top-level parts are those of the fixture `none`, the baselines of sub-projects 6 and 7 against
 * which every series is judged (main spec 22.9.2). Plan 8I (change 10) adds the parts of the other fixtures ([fixtures]),
 * such as `assist`'s, each written only after its series passed that judgement, which `compare` shows beside it as a
 * reference that does not decide. [part] is the one lookup and [with] the one writer of every part.
 */
@Serializable
data class Baseline(
    val devices: Map<String, BaselinePart> = emptyMap(),
    val multiTurn: Map<String, BaselinePart> = emptyMap(),
    val fixtures: Map<String, FixtureParts> = emptyMap(),
) {
    /** [device]'s part of [fixture]'s suite, or of its multi-turn tasks, or null when there is none. */
    fun part(device: String, multiTurn: Boolean, fixture: String): BaselinePart? =
        if (fixture == EvaluationSession.NONE) FixtureParts(devices, this.multiTurn).part(device, multiTurn) else fixtures[fixture]?.part(device, multiTurn)

    /** The baseline with [part] as [device]'s part of [part]'s fixture, of its suite or of its multi-turn tasks, replacing only that part. */
    fun with(device: String, part: BaselinePart, multiTurn: Boolean = false): Baseline {
        val fixture = part.customizations
        if (fixture != EvaluationSession.NONE) return copy(fixtures = fixtures + (fixture to (fixtures[fixture] ?: FixtureParts()).with(device, part, multiTurn)))
        val parts = FixtureParts(devices, this.multiTurn).with(device, part, multiTurn)
        return copy(devices = parts.devices, multiTurn = parts.multiTurn)
    }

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

        /**
         * A device's part from its live suite's [report]: each task that ran, with its passes and runs, its fixture, and the
         * [datamarking] that its runs used, the report's own unless the runs used Kestrel's own setting, whose state the
         * caller read (plan 8I, change 10).
         */
        fun part(report: Report, datamarking: Boolean? = report.datamarking): BaselinePart {
            problem(report)?.let { throw IllegalArgumentException(it) }
            return BaselinePart(
                report.commit, report.model, report.tasks.filter { it.runs > 0 }.associate { it.task to BaselineTask(it.passes, it.runs) }, datamarking,
                report.customizations,
            )
        }

        private val COMMIT = Regex("[0-9a-f]{40}")
    }
}
