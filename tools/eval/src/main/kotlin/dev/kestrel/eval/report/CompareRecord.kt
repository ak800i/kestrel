package dev.kestrel.eval.report

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.nio.file.Files
import java.nio.file.Path

/**
 * `compare.json` (plan 8I, changes 9 and 13): `compare`'s judgement of one series, written into the series' newest folder,
 * so that the results are written from the judgement of exactly the runs that they report. [folders] are the names of the
 * series' merged folders in their order, then its re-runs' folder ([rerunFolder]); [label] is its line's label; [against]
 * the fixture of the baseline's part that decided, always `none` (main spec 22.9.2); [first] the judgement of the first
 * runs and [final] the one after the re-runs, the same when none ran; [egress] the egress check of every folder; and
 * [reference] the judgement against the fixture's own part, which informs and does not decide, or null.
 */
@Serializable
data class CompareRecord(
    val folders: List<String>,
    val label: String,
    val against: String,
    val first: Judgement,
    val final: Judgement,
    val rerunFolder: String?,
    val egress: EgressSummary?,
    val reference: Judgement?,
) {
    fun write(folder: Path) {
        Files.writeString(folder.resolve(FILE), JSON.encodeToString(serializer(), this) + "\n")
    }

    companion object {
        const val FILE = "compare.json"
        private val JSON = Json { prettyPrint = true }

        /** The record in [folder], or null when `compare` wrote none there. */
        fun read(folder: Path): CompareRecord? = folder.resolve(FILE).takeIf { Files.isRegularFile(it) }?.let { JSON.decodeFromString(serializer(), Files.readString(it)) }
    }
}
