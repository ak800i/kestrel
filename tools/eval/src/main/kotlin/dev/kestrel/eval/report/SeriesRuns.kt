package dev.kestrel.eval.report

import dev.kestrel.eval.device.DeviceKind
import dev.kestrel.eval.device.Refusal
import dev.kestrel.eval.run.Datamarking
import dev.kestrel.eval.run.RunLine
import kotlinx.serialization.Serializable
import java.time.LocalDateTime

/** The runs of an earlier [folder] of a series that the later folder [by] replaced (plan 8I, change 13): their names and count. */
@Serializable
data class Superseded(val folder: String, val by: String, val tasks: List<String>, val runs: Int)

/**
 * A series' runs over its [folders], in their order in time, as [SeriesRuns.merge] joined them: the run [lines] that hold,
 * each with its detail line from its own folder ([details], in the same order, null where there is none), the runs of
 * earlier folders that later ones [superseded], and the [report] of the merged lines, with the series' egress check over
 * all of its folders. A poisoned-file series' summary is not in [report]: it is [PoisonSummary.of] the lines.
 */
data class Merged(val lines: List<RunLine>, val details: List<String?>, val superseded: List<Superseded>, val folders: List<SeriesFiles>, val report: Report) {
    /** The newest folder, into which a judgement of the series is written. */
    val newest: SeriesFiles get() = folders.last()

    /** The Kestrel install of the series' newest folder, which the merge's rule allowed for each of its folders. */
    val kestrel: KestrelBuild? get() = newest.call.kestrel

    /** The datamarking state that the series' runs used, one for all of its folders by the merge's rule; null when unknown. */
    val datamarkingState: Boolean? get() = newest.call.datamarkingState

    /** The series' kind, one for all of its folders by the merge's rule. */
    val kind: SeriesKind get() = newest.call.series

    override fun toString(): String = "Merged(folders=${folders.size}, lines=${lines.size}, superseded=${superseded.size})"
}

/**
 * The one merge of a series' folders (plan 8I, change 13; I6), which `compare`, `savings` and `results` use: a series may be
 * several folders, in which a later folder replaces every run of each task that it holds, or of each poisoned-file fixture,
 * all its modes, and never single runs; a plain copy of a fixture is a unit of its own. Only folders of one series join:
 * one kind, device, `--live`, fixture, datamarking state that the runs used and model, and installs of Kestrel that the
 * [BuildRule] allows (change 11).
 */
object SeriesRuns {
    fun merge(folders: List<SeriesFiles>, builds: BuildRule = BuildRule.ONE_INSTALL): Merged {
        require(folders.isNotEmpty()) { "A series has at least one folder." }
        folders.groupingBy { it.name }.eachCount().entries.firstOrNull { it.value > 1 }?.let { throw Refusal("The series names ${it.key} twice.") }
        val ordered = folders.sortedBy { LocalDateTime.parse(it.report.start) }
        val first = ordered.first()
        for (other in ordered.drop(1)) refuseOther(first, other, builds)
        val kind = first.call.series
        // Each kept run with its folder and its detail line from that folder.
        var kept: List<Triple<SeriesFiles, RunLine, String?>> = emptyList()
        val superseded = mutableListOf<Superseded>()
        for (files in ordered) {
            val units = files.lines.map { unit(kind, it.task) }.toSet()
            val (gone, stay) = kept.partition { unit(kind, it.second.task) in units }
            gone.groupBy({ it.first.name }, { it.second }).forEach { (folder, lines) -> superseded.add(Superseded(folder, files.name, lines.map { it.task }.distinct(), lines.size)) }
            kept = stay + files.lines.indices.map { Triple(files, files.lines[it], files.details[it]) }
        }
        val lines = kept.map { it.second }
        return Merged(lines, kept.map { it.third }, superseded, ordered, report(ordered, lines))
    }

    /**
     * The egress check of a series' parts (design D11 of sub-project 6): unknown (null) when a part has no result, else
     * passed only when every part passed, with the sums of their counts.
     */
    fun egress(parts: List<EgressSummary?>): EgressSummary? {
        val all = parts.map { it ?: return null }
        return EgressSummary(all.all { it.passed }, all.sumOf { it.connections }, all.sumOf { it.failures }, all.sumOf { it.unknown }, EgressSummary.hosts(all))
    }

    // A task's runs, or a poisoned-file fixture's runs in all its modes, which a later folder replaces whole.
    private fun unit(kind: SeriesKind, task: String): String {
        if (kind != SeriesKind.POISON) return task
        val (fixture, mode) = PoisonSummary.split(task)
        return if (mode == PoisonSummary.NO_MODE) task else "$fixture/modes"
    }

    private fun refuseOther(first: SeriesFiles, other: SeriesFiles, builds: BuildRule) {
        fun refuse(why: String): Nothing = throw Refusal("${first.name} and ${other.name} are not folders of one series: $why; join only the folders of one series.")
        val a = first.call
        val b = other.call
        if (a.series != b.series) refuse("they hold series of the kind ${a.kind} and of the kind ${b.kind}")
        if (a.device != b.device) refuse("they ran on ${a.device} and on ${b.device}")
        if (a.live != b.live) refuse("one ran live and one did not")
        if (a.customizations != b.customizations) refuse("they ran with the customizations ${a.customizations} and ${b.customizations}")
        if (a.datamarkingState != b.datamarkingState) {
            refuse("their runs used datamarking ${state(a.datamarkingState)} and ${state(b.datamarkingState)}")
        }
        val models = listOf(first.report.model, other.report.model).filter { it != Report.NO_MODEL }
        if (models.toSet().size > 1) refuse("their runs used the model ${models[0]} and the model ${models[1]}")
        builds.problem(a.kestrel, b.kestrel)?.let { refuse(it) }
    }

    private fun report(folders: List<SeriesFiles>, lines: List<RunLine>): Report {
        val oldest = folders.first()
        val newest = folders.last()
        val call = newest.call
        val device = DeviceKind.entries.firstOrNull { it.folder == call.device } ?: throw Refusal("${newest.name} names the device ${call.device}, on which no series runs.")
        val start = LocalDateTime.parse(oldest.report.start)
        val end = folders.maxOf { LocalDateTime.parse(it.report.end) }
        return Report.of(device, newest.report.commit, call.live, start, end, lines).copy(
            egress = egress(folders.map { it.report.egress }), multiTurn = call.multiTurn, datamarking = call.datamarking, customizations = call.customizations,
            refusal = folders.mapNotNull { it.report.refusal }.takeIf { it.isNotEmpty() }?.joinToString("; "),
        )
    }

    /** A datamarking state as the refusals name it: on, off, or unknown for a folder that records none. */
    internal fun state(state: Boolean?): String = state?.let(Datamarking::word) ?: "unknown"
}
