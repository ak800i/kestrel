package dev.kestrel.eval.report

import dev.kestrel.eval.device.Refusal
import dev.kestrel.eval.run.RunLine
import java.nio.file.Files
import java.nio.file.Path

/**
 * One results folder of a series as `compare`, `savings` and `results` read it (plan 8I, Task 5; M4), by this one reader:
 * its call with the Kestrel install that ran it (`suite.json`), its report (`report.json`), and its runs' lines
 * (`runs.txt`, read by [SuiteFolder]). toString names the folder and counts only.
 */
data class SeriesFiles(val folder: Path, val call: SuiteCall, val report: Report, val lines: List<RunLine>) {
    /** The folder's name, `<device><suffix>-<yyyyMMdd-HHmmss>`, by which the series' records name it. */
    val name: String get() = folder.fileName.toString()

    override fun toString(): String = "SeriesFiles($name, kind=${call.kind}, lines=${lines.size})"

    companion object {
        /** The files of [folder]; a folder without `suite.json` or `report.json`, whose series is unknown or did not end, is refused. */
        fun read(folder: Path): SeriesFiles {
            val runs = SuiteFolder.read(folder)
            val call = runs.call ?: throw Refusal("$folder has no suite.json, so nothing names its series, its fixture and its Kestrel install.")
            val report = folder.resolve(REPORT)
            if (!Files.isRegularFile(report)) throw Refusal("$folder has no report.json: its series did not end; resume it with --resume.")
            return SeriesFiles(folder, call, Report.read(report), runs.blocks.flatMap { block -> block.runs.map { it.line } })
        }

        private const val REPORT = "report.json"
    }
}
