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
 * The trial's egress gate (plan 9B, decision 6, amendment A39): every capture in the trial's `egress` folder, judged by the
 * egress check's one rule for Kestrel's traffic, with Kestrel's UID and allowlist as `open` recorded them ([KESTREL_FILE]).
 * Every other UID, Android's own connections (UID -1) among them, is information: its destinations are recorded in the
 * capture's report, `<capture>.txt` beside it, and never fail the gate. A trial without a capture or without Kestrel's
 * record is refused, and one with a capture that is not whole ([BenchmarkCapture.incomplete]) fails the gate.
 */
object BenchmarkEgress {
    const val FOLDER = "egress"
    const val KESTREL_FILE = "kestrel.json"
    const val EXIT_EGRESS = 22
    private val JSON = Json { ignoreUnknownKeys = false }

    fun judge(trial: Path): List<Pair<String, EgressResult>> {
        val folder = trial.resolve(FOLDER)
        val kestrelFile = folder.resolve(KESTREL_FILE)
        if (!folder.isDirectory() || !Files.exists(kestrelFile)) throw Refusal("The trial's folder $trial holds no egress record of its open.")
        val kestrel = JSON.decodeFromString(KestrelEgress.serializer(), kestrelFile.readText())
        val captures = folder.listDirectoryEntries("*.pcap").sorted()
        if (captures.isEmpty()) throw Refusal("The trial's folder $trial holds no capture.")
        val incomplete = BenchmarkCapture.incomplete(folder)
        if (incomplete.isNotEmpty()) throw EgressFailed("The trial's egress gate cannot judge a capture that is not whole: ${incomplete.joinToString("; ")} (plan 9B, decision 6).")
        return captures.map { capture ->
            val result = EgressCheck.judge(PcapReader.read(Files.readAllBytes(capture)), kestrel.uid, kestrel.hosts, kestrel.modelHosts, OtherUids.Recorded)
            Files.writeString(capture.resolveSibling(capture.fileName.toString().removeSuffix(".pcap") + ".txt"), result.text())
            capture.fileName.toString() to result
        }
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
