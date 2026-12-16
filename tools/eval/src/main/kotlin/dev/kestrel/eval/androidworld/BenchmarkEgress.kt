package dev.kestrel.eval.androidworld

import dev.kestrel.eval.device.Refusal
import dev.kestrel.eval.egress.EgressCheck
import dev.kestrel.eval.egress.EgressResult
import dev.kestrel.eval.egress.OtherUids
import dev.kestrel.eval.egress.PcapReader
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.isDirectory
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.readText

/** A trial's egress gate failed: the tool ends with [EXIT_EGRESS] and names each offending UID and destination. */
class EgressFailed(message: String) : Exception(message)

/** Kestrel's side of a trial's egress gate, which `open` writes into the trial's folder: its UID and its allowlist. */
@Serializable
data class KestrelEgress(val uid: Int, val hosts: List<String>, val modelHosts: List<String>)

/**
 * The benchmark's allowlist for the other UIDs, `tools\androidworld\egress-allowlist.json` (plan 9B, decision 6): its
 * destinations, addresses or names (`*.domain` for a domain's hosts), and for each the app that used it in the reviewed
 * capture.
 */
@Serializable
data class BenchmarkAllowlist(val destinations: List<String>, val apps: Map<String, String> = emptyMap())

/**
 * The trial's egress gate (plan 9B, decision 6): every capture in the trial's `egress` folder, judged with Kestrel's UID
 * and allowlist as `open` recorded them ([KESTREL_FILE]) and the benchmark's allowlist for every other UID. A trial
 * without a capture or without Kestrel's record is refused, and so is one without the benchmark's allowlist (written in
 * Task 6), except a probe's or a setup's (decision 27, B3, B6 and B7): there the other UIDs' destinations are recorded for review, not judged.
 */
object BenchmarkEgress {
    const val FOLDER = "egress"
    const val KESTREL_FILE = "kestrel.json"
    const val EXIT_EGRESS = 22
    private val JSON = Json { ignoreUnknownKeys = false }

    fun judge(trial: Path, allowlist: Path): List<Pair<String, EgressResult>> {
        val folder = trial.resolve(FOLDER)
        val kestrelFile = folder.resolve(KESTREL_FILE)
        if (!folder.isDirectory() || !Files.exists(kestrelFile)) throw Refusal("The trial's folder $trial holds no egress record of its open.")
        val others = when {
            Files.exists(allowlist) -> OtherUids.Allowed(JSON.decodeFromString(BenchmarkAllowlist.serializer(), allowlist.readText()).destinations)
            Files.exists(trial.resolve(BenchmarkManifest.FILE)) && BenchmarkManifest.read(trial).kind in BenchmarkManifest.BEFORE_ALLOWLIST -> OtherUids.Recorded
            else -> throw Refusal("The benchmark's egress allowlist $allowlist does not exist yet (plan 9B, Task 6 writes it).")
        }
        val kestrel = JSON.decodeFromString(KestrelEgress.serializer(), kestrelFile.readText())
        val captures = folder.listDirectoryEntries("*.pcap").sorted()
        if (captures.isEmpty()) throw Refusal("The trial's folder $trial holds no capture.")
        return captures.map { it.fileName.toString() to EgressCheck.judge(PcapReader.read(Files.readAllBytes(it)), kestrel.uid, kestrel.hosts, kestrel.modelHosts, others) }
    }

    /** Throws [EgressFailed] with every failure of [judged], each under its capture's name. */
    fun gate(judged: List<Pair<String, EgressResult>>) {
        val failures = judged.flatMap { (name, result) -> result.failures.map { "$name: $it" } }
        if (failures.isNotEmpty()) throw EgressFailed("The trial's egress gate failed: ${failures.joinToString("; ")} (plan 9B, decision 6).")
    }

    fun record(trial: Path, kestrel: KestrelEgress) {
        val folder = Files.createDirectories(trial.resolve(FOLDER))
        Files.writeString(folder.resolve(KESTREL_FILE), JSON.encodeToString(KestrelEgress.serializer(), kestrel))
    }
}
