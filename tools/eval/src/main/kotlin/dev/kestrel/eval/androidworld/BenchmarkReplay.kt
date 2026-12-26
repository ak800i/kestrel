package dev.kestrel.eval.androidworld

import dev.kestrel.eval.device.Clock
import dev.kestrel.eval.device.Device
import dev.kestrel.eval.device.Refusal
import dev.kestrel.eval.device.waitUntil
import dev.kestrel.eval.hook.Hooks
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.nio.file.Files
import java.nio.file.Path
import java.util.Locale
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/**
 * `androidworld replay` (plan 9B's fast loop): one recorded request of a trial's task, sent again by Kestrel on kestrel-aw
 * with the code of the installed build, [samples] times, without AndroidWorld and without a run. It takes the attempt of
 * [task] from the trial's `tasks.jsonl` (its newest one that recorded its requests), the record of its request at [step]
 * of [kind] (`step` or `audit`) from the trial's `requests/<attempt>.jsonl`, which Kestrel's run wrote, puts it into
 * Kestrel's files, sets Kestrel's network time as a task does, starts `benchmark-replay` and waits for its result, which
 * it keeps in the trial's `replays` folder and prints: the recorded reply's choice and each sample's, with the safety
 * check's judgement of a step's call, and how many samples chose otherwise than the run did.
 */
class BenchmarkReplay(
    private val device: Device,
    private val hooks: Hooks,
    private val clock: Clock,
    private val print: (String) -> Unit,
    private val stamp: () -> String,
    private val pcTime: () -> Long = System::currentTimeMillis,
) {
    /** Replays the request and returns the file of its result. */
    fun replay(trial: Path, task: String, step: Int, kind: String, samples: Int): Path {
        val attempt = attemptOf(trial, task)
        // Decision 8: Kestrel's network time is the PC's UTC time, which a restart of its process, as an install's, unsets.
        val time = hooks.benchmarkClock(utc = pcTime())
        if (time["clock"] != "set") throw Refusal("Kestrel did not set its network time: $time")
        val line = recordOf(trial.resolve(AndroidWorldCommand.REQUESTS).resolve("$attempt.jsonl"), kind, step)
        val name = "replay-" + stamp().replace(Regex("[^A-Za-z0-9]"), "")
        val folder = Files.createDirectories(trial.resolve(REPLAYS))
        val local = folder.resolve("$name.record.jsonl")
        Files.writeString(local, line + "\n")
        val record = "$FOLDER/$name.jsonl"
        device.push(local, TEMPORARY)
        device.idempotent("run-as $KESTREL sh -c 'mkdir -p $FOLDER && cat $TEMPORARY > $record' && rm -f $TEMPORARY")
        val started = hooks.benchmarkReplay(name, samples)
        if (started["replay"] != "started") throw Refusal("Kestrel did not start the replay: $started")
        var result: String? = null
        val done = clock.waitUntil(LIMIT, EVERY) {
            val state = hooks.benchmarkReplayState(name)
            result = state["result"]
            state["replay"] == "done"
        }
        val file = result
        if (!done || file == null) throw Refusal("Kestrel's replay $name did not end within ${LIMIT.inWholeMinutes} minutes.")
        val text = device.execOut(listOf("run-as", KESTREL, "cat", file))
        val out = folder.resolve("$name.json")
        Files.writeString(out, text)
        device.idempotent("run-as $KESTREL rm -f $record $file")
        report(task, attempt, Json.parseToJsonElement(text).jsonObject).forEach(print)
        print("result=$out")
        return out
    }

    companion object {
        const val STEP = "step"
        const val AUDIT = "audit"
        val KINDS = setOf(STEP, AUDIT)

        /** The most replies of one replay: Kestrel's BenchmarkReplays.MAX_SAMPLES. */
        const val MAX_SAMPLES = 10

        /** The folder of a trial's replays. */
        const val REPLAYS = "replays"
        private const val KESTREL = "dev.kestrel"
        private const val FOLDER = "files/benchmark-replays"
        private const val TEMPORARY = "/data/local/tmp/kestrel-replay.jsonl"
        private val LIMIT: Duration = 5.minutes
        private val EVERY: Duration = 1.seconds
        private val JSON = Json { ignoreUnknownKeys = true }

        /** The newest attempt of [task] in [trial]'s `tasks.jsonl` that has a record of its requests. */
        fun attemptOf(trial: Path, task: String): String {
            val tasks = trial.resolve(TASKS)
            if (!Files.isRegularFile(tasks)) throw Refusal("$trial holds no $TASKS.")
            val attempts = Files.readAllLines(tasks).filter { it.isNotBlank() }
                .map { JSON.parseToJsonElement(it).jsonObject }
                .filter { it["task"]?.jsonPrimitive?.contentOrNull == task }
                .mapNotNull { it["attempt"]?.jsonPrimitive?.contentOrNull }
            if (attempts.isEmpty()) throw Refusal("$TASKS of $trial has no attempt of $task.")
            return attempts.lastOrNull { Files.isRegularFile(trial.resolve(AndroidWorldCommand.REQUESTS).resolve("$it.jsonl")) }
                ?: throw Refusal("No attempt of $task in $trial recorded its requests; a build with the requests' record must run it first.")
        }

        /** The line of [file] that records the request of [kind] at [step], the last one when the step asked twice. */
        fun recordOf(file: Path, kind: String, step: Int): String {
            val lines = Files.readAllLines(file).filter { it.isNotBlank() }
            val heads = lines.map { JSON.parseToJsonElement(it).jsonObject.let { o -> o["kind"]?.jsonPrimitive?.contentOrNull to o["step"]?.jsonPrimitive?.intOrNull } }
            val at = heads.indexOfLast { it == kind to step }
            if (at < 0) {
                val recorded = heads.joinToString(", ") { "${it.first}@${it.second}" }
                throw Refusal("$file records no $kind request at step $step; it records $recorded.")
            }
            return lines[at]
        }

        /** The lines that a replay's [result] prints. */
        fun report(task: String, attempt: String, result: JsonObject): List<String> {
            result.text("error")?.let { return listOf("replay of $task ($attempt) failed: $it") }
            val rebuilt = result["rebuilt"]?.jsonObject ?: JsonObject(emptyMap())
            val recorded = result["recorded"] as? JsonObject
            val samples = (result["samples"] as? JsonArray).orEmpty().map { it.jsonObject }
            val seconds = String.format(Locale.ROOT, "%.1f", (result["millis"]?.jsonPrimitive?.contentOrNull?.toLongOrNull() ?: 0L) / 1000.0)
            val lines = mutableListOf(
                "replay of $task ($attempt), ${result.text("kind")} at step ${result.text("step")}, ${result.text("role")} model ${result.text("model")}: " +
                    "${samples.size} samples in $seconds s",
                "rebuilt: maxOutputTokens ${rebuilt.text("maxOutputTokens")} (recorded ${rebuilt.text("recordedMaxOutputTokens")}), " +
                    "reasoning ${rebuilt.text("reasoning") ?: "none"} (recorded ${rebuilt.text("recordedReasoning") ?: "none"}), " +
                    "system prompt changed ${yesNo(rebuilt["systemChanged"])}, tools changed ${yesNo(rebuilt["toolsChanged"])}, " +
                    "images left out ${rebuilt.text("imagesLeftOut")}",
                "recorded: " + (recorded?.let(::choice) ?: "no reply"),
            )
            samples.forEach { sample ->
                val head = "sample ${sample.text("sample")} (${sample.text("millis")} ms" + (sample.text("credits")?.let { ", $it credits" } ?: "") + "): "
                lines += head + (sample.text("error")?.let { "error $it" } ?: choice(sample))
            }
            val before = recorded?.text("choice")
            val changed = samples.count { it.text("error") == null && it.text("choice") != before }
            lines += if (before == null) "the run recorded no reply to compare with" else "choice changed in $changed of ${samples.size} samples"
            return lines
        }

        private fun choice(reply: JsonObject): String {
            val judgement = (reply["judgement"] as? JsonObject)?.let { " → safety ${it.text("decision")} (${it.text("category")}, rule ${it.text("rule")})" }.orEmpty()
            val invalid = reply.text("invalid")?.let { " invalid $it" }.orEmpty()
            val call = (reply["call"] as? JsonObject)?.let { " call ${it.text("name")} ${it["arguments"]}" }.orEmpty()
            return "${reply.text("choice")}$invalid$judgement; stop ${reply.text("stop")}, output ${reply.text("outputTokens")} tokens " +
                "(reasoning ${reply.text("reasoningTokens")});$call"
        }

        private fun JsonObject.text(name: String): String? = (this[name] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.contentOrNull

        private fun yesNo(element: JsonElement?): String = when ((element as? JsonPrimitive)?.contentOrNull) {
            "true" -> "yes"
            "false" -> "no"
            else -> "unknown"
        }

        private const val TASKS = "tasks.jsonl"
    }
}
