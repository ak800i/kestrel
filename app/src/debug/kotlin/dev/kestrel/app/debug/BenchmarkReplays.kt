package dev.kestrel.app.debug

import android.content.Context
import android.os.SystemClock
import android.telephony.TelephonyManager
import dev.kestrel.agent.port.ModelChoice
import dev.kestrel.agent.replay.RequestRecord
import dev.kestrel.agent.replay.RequestReplay
import dev.kestrel.agent.transcript.RequestFailure
import dev.kestrel.app.AppGraph
import dev.kestrel.app.commands.AndroidDialer
import dev.kestrel.app.debug.TestHooks.HookError
import dev.kestrel.providers.chat.AssistantPart
import dev.kestrel.providers.chat.ChatResponse
import dev.kestrel.providers.http.ProviderException
import dev.kestrel.providers.profiles.ModelRole
import dev.kestrel.safety.EmergencyNumbers
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * The replay of one recorded request on kestrel-aw (plan 9B's fast loop; `benchmark-replay`): the record that
 * `:tools:eval` put into `files/benchmark-replays/<name>.jsonl` ([BenchmarkRequests]), built again with this build's code
 * ([RequestReplay.rebuild]) and sent [samples] times at once through the default profile's model of the record's role, as
 * a task sends it ([dev.kestrel.app.agent.AppModels.port]). Each reply's choice is judged as the run would judge it
 * ([RequestReplay.choice]), and so is the recorded reply's, and the result goes into `<name>.result.json`. A replay runs
 * in the background, because a hook's call ends after a minute: [start] begins it, and [state] reads whether it ended.
 */
internal class BenchmarkReplays(private val graph: AppGraph, private val context: Context) {
    /** Starts the replay of the record [name] with [samples] replies; `replay=started`. */
    fun start(name: String, samples: Int): String {
        val record = file(name, RECORD)
        if (!record.isFile) throw HookError("files/$FOLDER/$name$RECORD is not there")
        file(name, RESULT).delete()
        val job = SCOPE.launch { replay(name, record, samples) }
        JOBS.put(name, job)?.cancel()
        return "replay=started name=$name samples=$samples"
    }

    /** Whether the replay [name] runs or ended: `replay=running`, or `replay=done result=<path>`. */
    fun state(name: String): String {
        val result = file(name, RESULT)
        if (result.isFile) return "replay=done result=files/$FOLDER/$name$RESULT"
        if (JOBS[name]?.isActive == true) return "replay=running"
        throw HookError("no replay named $name runs or ended in this process")
    }

    private suspend fun replay(name: String, file: File, samples: Int) {
        val started = SystemClock.elapsedRealtime()
        val result = try {
            replayed(file.readText().trim(), samples)
        } catch (e: HookError) {
            buildJsonObject { put("error", e.message) }
        } catch (e: IllegalArgumentException) {
            buildJsonObject { put("error", "the record does not read: ${e.message}") }
        }
        val written = JsonObject(result + ("millis" to JsonPrimitive(SystemClock.elapsedRealtime() - started)))
        val partial = file(name, "$RESULT.partial")
        partial.writeText(written.toString() + "\n")
        partial.renameTo(file(name, RESULT))
    }

    private suspend fun replayed(line: String, samples: Int): JsonObject {
        val telephony = context.getSystemService(TelephonyManager::class.java)
        val decoded = BenchmarkRequests.decode(line, EmergencyNumbers { digits -> AndroidDialer.emergency(telephony, digits) })
        val record = decoded.record
        val rebuilt = RequestReplay.rebuild(record) ?: throw HookError("a vision parse's request holds a screenshot, which no record keeps, so it cannot be sent again")
        val port = graph.appModels.port(lightweight = record.model.takeIf { record.role == ModelRole.LIGHTWEIGHT }, ModelChoice.Auto)
            ?: throw HookError("Kestrel has no default profile")
        val versatile = port.model.versatile.id
        if (record.role == ModelRole.VERSATILE && versatile != record.model) {
            throw HookError("the profile's versatile model is $versatile, not the record's ${record.model}")
        }
        val (system, tools) = BenchmarkRequests.fixedPart(rebuilt)
        val replies = coroutineScope {
            (1..samples).map { sample ->
                async {
                    val began = SystemClock.elapsedRealtime()
                    try {
                        val priced = withTimeoutOrNull(SAMPLE_MILLIS) { port.call(record.role, rebuilt, record.step) }
                        if (priced == null) {
                            sample(sample, null, "timeout", SystemClock.elapsedRealtime() - began, record)
                        } else {
                            sample(sample, priced.response, null, SystemClock.elapsedRealtime() - began, record, priced.cost.credits)
                        }
                    } catch (e: ProviderException) {
                        sample(sample, null, RequestFailure.of(e.error).wire, SystemClock.elapsedRealtime() - began, record)
                    }
                }
            }.awaitAll()
        }
        return buildJsonObject {
            put("kind", BenchmarkRequests.kindOf(record))
            put("step", record.step)
            put("role", record.role.name.lowercase())
            put("model", record.model)
            put(
                "rebuilt",
                buildJsonObject {
                    put("systemChanged", decoded.systemSha256?.let { it != system })
                    put("toolsChanged", decoded.toolsSha256?.let { it != tools })
                    put("maxOutputTokens", rebuilt.maxOutputTokens)
                    put("recordedMaxOutputTokens", record.request.maxOutputTokens)
                    put("reasoning", rebuilt.reasoning?.name)
                    put("recordedReasoning", record.request.reasoning?.name)
                    put("imagesLeftOut", decoded.imagesLeftOut)
                },
            )
            put("recorded", decoded.response?.let { reply(it, record) } ?: JsonNull)
            put("samples", buildJsonArray { replies.forEach { add(it) } })
        }
    }

    private fun sample(number: Int, response: ChatResponse?, error: String?, millis: Long, record: RequestRecord, credits: Double? = null) = buildJsonObject {
        put("sample", number)
        put("millis", millis)
        credits?.let { put("credits", it) }
        put("error", error)
        response?.let { reply(it, record) }?.forEach { (key, value) -> put(key, value) }
    }

    // A reply's choice as the run reads it, with its stop, its usage and its first call.
    private fun reply(response: ChatResponse, record: RequestRecord): JsonObject {
        val choice = RequestReplay.choice(record, response)
        val call = response.message.parts.filterIsInstance<AssistantPart.ToolCall>().firstOrNull()
        return buildJsonObject {
            put("choice", choice.key)
            put("invalid", choice.invalid)
            put(
                "judgement",
                choice.judgement?.let {
                    buildJsonObject {
                        put("category", it.category)
                        put("decision", it.decision)
                        put("rule", it.rule)
                    }
                } ?: JsonNull,
            )
            put(
                "call",
                call?.let {
                    buildJsonObject {
                        put("name", it.name)
                        put("arguments", it.arguments)
                    }
                } ?: JsonNull,
            )
            put("stop", response.stop.name)
            put("outputTokens", response.usage.output)
            put("reasoningTokens", response.usage.reasoning)
        }
    }

    private fun file(name: String, suffix: String) = File(context.filesDir, "$FOLDER/$name$suffix")

    override fun toString(): String = "BenchmarkReplays"

    companion object {
        /** The folder of the replays' records and results under Kestrel's files folder. */
        const val FOLDER = "benchmark-replays"
        const val RECORD = ".jsonl"
        const val RESULT = ".result.json"

        /** The most replies that one replay sends. */
        const val MAX_SAMPLES = 10

        // A reply's limit, past which a sample counts as a timeout.
        private const val SAMPLE_MILLIS = 120_000L
        private val SCOPE = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        private val JOBS = ConcurrentHashMap<String, Job>()
    }
}
