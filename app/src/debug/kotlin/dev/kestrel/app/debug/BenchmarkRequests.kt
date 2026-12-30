package dev.kestrel.app.debug

import dev.kestrel.agent.AgentSettings
import dev.kestrel.agent.NetworkAccess
import dev.kestrel.agent.loop.AuditEvidence
import dev.kestrel.agent.loop.ResultScreen
import dev.kestrel.agent.observe.ObservationTable
import dev.kestrel.agent.observe.TableEntry
import dev.kestrel.agent.port.FormattingTrace
import dev.kestrel.agent.port.RequestRecorder
import dev.kestrel.agent.replay.JudgeInputs
import dev.kestrel.agent.replay.RequestRecord
import dev.kestrel.providers.chat.AssistantPart
import dev.kestrel.providers.chat.ChatMessage
import dev.kestrel.providers.chat.ChatRequest
import dev.kestrel.providers.chat.ChatResponse
import dev.kestrel.providers.chat.Part
import dev.kestrel.providers.chat.ReasoningLevel
import dev.kestrel.providers.chat.ReasoningState
import dev.kestrel.providers.chat.RequestStyle
import dev.kestrel.providers.chat.StopReason
import dev.kestrel.providers.chat.ToolChoice
import dev.kestrel.providers.chat.Usage
import dev.kestrel.providers.http.RequestMeta
import dev.kestrel.providers.profiles.ModelRole
import dev.kestrel.safety.AgentFreeApps
import dev.kestrel.safety.EmergencyNumbers
import dev.kestrel.safety.SafetySettings
import dev.kestrel.safety.TaskSafetyRecord
import dev.kestrel.screen.model.IntRect
import dev.kestrel.screen.model.ScreenSnapshot
import dev.kestrel.screen.model.ScrollAxis
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.int
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.put
import java.io.File
import java.security.MessageDigest
import java.util.Locale

/**
 * The record of a benchmark command's requests (plan 9B's fast loop): one JSON line for each request that its run sent to
 * a model, with the model's reply, which `:tools:eval` pulls into the trial's `requests/<attempt>.jsonl` and which
 * `benchmark-replay` reads back ([decode]) to send it again with this build's code ([dev.kestrel.agent.replay.RequestReplay]);
 * and one line of the kind `formatting` for each reading of a list's formatting, its measurements only ([FormattingTrace]).
 * Every value on kestrel-aw is AndroidWorld's fixture data (decision 19). A screenshot is never written (spec 11.6, D35):
 * an image part is its type and size only, nor is the text of Claude's thinking ([ReasoningState.withoutThinkingText]), and a decoded request leaves it out and counts it. A step's system prompt and
 * tools are written as their SHA-256 only, because a replay builds them again; the vault's values never reach the record
 * ([TaskSafetyRecord]).
 */
internal object BenchmarkRequests {
    /** A decoded line: the record, the reply that the run got (null after an error), and the images that it left out. */
    class Decoded(val record: RequestRecord, val response: ChatResponse?, val imagesLeftOut: Int, val systemSha256: String?, val toolsSha256: String?) {
        override fun toString(): String = "Decoded(record=$record, imagesLeftOut=$imagesLeftOut)"
    }

    /** The line of [record] and its [response]. */
    fun encode(record: RequestRecord, response: ChatResponse?): String = buildJsonObject {
        put("v", VERSION)
        put("kind", kindOf(record))
        put("step", record.step)
        put("role", record.role.name.lowercase(Locale.ROOT))
        put("model", record.model)
        put("request", request(record.request))
        when (record) {
            is RequestRecord.Step -> {
                put("settings", JSON.encodeToJsonElement(Settings.serializer(), Settings.of(record.settings)))
                put("judge", judge(record.judge))
            }
            is RequestRecord.Audit -> put("evidence", JSON.encodeToJsonElement(Evidence.serializer(), Evidence.of(record.evidence)))
            is RequestRecord.Parse -> Unit
        }
        put("response", response?.let(::response) ?: JsonNull)
    }.toString()

    /** The record of [line], with the device's own [emergency] check in a step's settings, which no record can hold. */
    fun decode(line: String, emergency: EmergencyNumbers): Decoded {
        val root = JSON.parseToJsonElement(line).jsonObject
        val step = root.getValue("step").jsonPrimitive.int
        val role = ModelRole.valueOf(root.getValue("role").jsonPrimitive.content.uppercase(Locale.ROOT))
        val model = root.getValue("model").jsonPrimitive.content
        val requestJson = root.getValue("request").jsonObject
        val (request, images) = request(requestJson)
        val record = when (val kind = root.getValue("kind").jsonPrimitive.content) {
            STEP -> RequestRecord.Step(
                step, role, model, request,
                JSON.decodeFromJsonElement(Settings.serializer(), root.getValue("settings")).restore(emergency),
                judge(root.getValue("judge").jsonObject),
            )
            AUDIT -> RequestRecord.Audit(step, role, model, request, JSON.decodeFromJsonElement(Evidence.serializer(), root.getValue("evidence")).restore())
            PARSE -> RequestRecord.Parse(step, role, model, request)
            else -> throw IllegalArgumentException("a request record of the kind $kind")
        }
        val response = (root["response"] as? JsonObject)?.let(::response)
        return Decoded(record, response, images, requestJson["systemSha256"]?.jsonPrimitive?.contentOrNull, requestJson["toolsSha256"]?.jsonPrimitive?.contentOrNull)
    }

    /** The kind of [record] as a line names it. */
    fun kindOf(record: RequestRecord): String = when (record) {
        is RequestRecord.Step -> STEP
        is RequestRecord.Audit -> AUDIT
        is RequestRecord.Parse -> PARSE
    }

    /** The SHA-256 of [request]'s system prompt and of its tools, in hex, as a line keeps them. */
    fun fixedPart(request: ChatRequest): Pair<String, String> =
        sha256(request.system) to sha256(request.tools.joinToString("\n") { "${it.name}\n${it.description}\n${it.parameters}" })

    /** The line of a reading's formatting [trace]: counts and coordinates only, which no replay reads. */
    fun encode(trace: FormattingTrace): String = buildJsonObject {
        put("v", VERSION)
        put("kind", FORMATTING)
        put("step", trace.step)
        put("trace", JSON.encodeToJsonElement(FormattingTrace.serializer(), trace))
    }.toString()

    /** A recorder that appends each request of a command, and each formatting trace, to [file]. */
    class FileRecorder(private val file: File) : RequestRecorder {
        override suspend fun recorded(record: RequestRecord, response: ChatResponse?) = append(encode(record, response))

        override suspend fun traced(trace: FormattingTrace) = append(encode(trace))

        private suspend fun append(line: String) = withContext(Dispatchers.IO) {
            file.parentFile?.mkdirs()
            file.appendText(line + "\n")
        }

        override fun toString(): String = "FileRecorder"
    }

    const val STEP = "step"
    const val AUDIT = "audit"
    const val PARSE = "parse"
    const val FORMATTING = "formatting"
    private const val VERSION = 1
    private val WEB_ADDRESSES = MapSerializer(String.serializer(), String.serializer())

    private val JSON = Json {
        encodeDefaults = true
        ignoreUnknownKeys = true
    }

    private fun request(request: ChatRequest): JsonObject {
        val (system, tools) = fixedPart(request)
        return buildJsonObject {
            put("systemSha256", system)
            put("toolsSha256", tools)
            put("messages", JsonArray(request.messages.map(::message)))
            put("toolChoice", request.toolChoice.name)
            put("reasoning", request.reasoning?.name)
            put("maxOutputTokens", request.maxOutputTokens)
            request.temperature?.let { put("temperature", it) }
            put("cacheKey", request.cacheKey)
            request.jsonSchema?.let { put("jsonSchema", it) }
            put("taskId", request.meta.taskId)
            put("agentStep", request.meta.agentStep)
            put("context", request.context)
            request.cacheAfter?.let { put("cacheAfter", it) }
        }
    }

    // The request of a line, without its system prompt and tools, which a replay builds again, and without its images,
    // which no line holds: a message that held images only is left out, and the cached prefix's mark moves with it.
    private fun request(json: JsonObject): Pair<ChatRequest, Int> {
        var images = 0
        val messages = mutableListOf<ChatMessage>()
        var cacheAfter = json["cacheAfter"]?.jsonPrimitive?.intOrNull
        json.getValue("messages").jsonArray.forEachIndexed { index, element ->
            val (message, dropped) = message(element.jsonObject)
            images += dropped
            if (message != null) {
                messages += message
            } else {
                cacheAfter = cacheAfter?.let { if (index <= it) it - 1 else it }
            }
        }
        val request = ChatRequest(
            system = "",
            messages = messages,
            toolChoice = ToolChoice.valueOf(json.getValue("toolChoice").jsonPrimitive.content),
            reasoning = json["reasoning"]?.jsonPrimitive?.contentOrNull?.let(ReasoningLevel::valueOf),
            maxOutputTokens = json.getValue("maxOutputTokens").jsonPrimitive.int,
            temperature = json["temperature"]?.jsonPrimitive?.contentOrNull?.toDouble(),
            cacheKey = json["cacheKey"]?.jsonPrimitive?.contentOrNull,
            jsonSchema = json["jsonSchema"] as? JsonObject,
            meta = RequestMeta(taskId = json["taskId"]?.jsonPrimitive?.contentOrNull, agentStep = json["agentStep"]?.jsonPrimitive?.booleanOrNull == true),
            context = json["context"]?.jsonPrimitive?.contentOrNull,
            cacheAfter = cacheAfter?.takeIf { it >= 0 },
        )
        return request to images
    }

    private fun message(message: ChatMessage): JsonObject = when (message) {
        is ChatMessage.User -> buildJsonObject {
            put(
                "user",
                buildJsonArray {
                    for (part in message.parts) {
                        add(
                            when (part) {
                                is Part.Text -> buildJsonObject { put("text", part.text) }
                                is Part.Image -> buildJsonObject {
                                    put("image", part.type.name)
                                    put("bytes", part.bytes.size)
                                }
                            },
                        )
                    }
                },
            )
        }
        is ChatMessage.Assistant -> buildJsonObject { put("assistant", JsonArray(message.parts.map(::assistantPart))) }
        is ChatMessage.ToolResult -> buildJsonObject {
            put(
                "result",
                buildJsonObject {
                    put("callId", message.callId)
                    put("name", message.name)
                    put("text", message.text)
                    put("failed", message.failed)
                },
            )
        }
    }

    // A message of a line and the images that it left out; null for a user message that held images only.
    private fun message(json: JsonObject): Pair<ChatMessage?, Int> {
        json["user"]?.let { parts ->
            val texts = parts.jsonArray.mapNotNull { it.jsonObject["text"]?.jsonPrimitive?.content?.let(Part::Text) }
            val images = parts.jsonArray.size - texts.size
            return (if (texts.isEmpty()) null else ChatMessage.User(texts)) to images
        }
        json["assistant"]?.let { parts -> return ChatMessage.Assistant(parts.jsonArray.map { assistantPart(it.jsonObject) }) to 0 }
        val result = json.getValue("result").jsonObject
        return ChatMessage.ToolResult(
            result.getValue("callId").jsonPrimitive.content,
            result.getValue("name").jsonPrimitive.content,
            result.getValue("text").jsonPrimitive.content,
            result.getValue("failed").jsonPrimitive.booleanOrNull == true,
        ) to 0
    }

    private fun assistantPart(part: AssistantPart): JsonObject = when (part) {
        is AssistantPart.Text -> buildJsonObject { put("text", part.text) }
        is AssistantPart.ToolCall -> buildJsonObject { put("call", call(part)) }
        is AssistantPart.Reasoning -> buildJsonObject {
            val state = part.state.withoutThinkingText()
            put(
                "reasoning",
                buildJsonObject {
                    put("style", state.style.name)
                    put("provider", state.providerId)
                    put("model", state.modelId)
                    put("payload", state.payload)
                },
            )
        }
    }

    private fun assistantPart(json: JsonObject): AssistantPart {
        json["text"]?.let { return AssistantPart.Text(it.jsonPrimitive.content) }
        json["call"]?.let { return call(it.jsonObject) }
        val state = json.getValue("reasoning").jsonObject
        return AssistantPart.Reasoning(
            ReasoningState(
                RequestStyle.valueOf(state.getValue("style").jsonPrimitive.content),
                state.getValue("provider").jsonPrimitive.content,
                state.getValue("model").jsonPrimitive.content,
                state.getValue("payload"),
            ),
        )
    }

    private fun call(call: AssistantPart.ToolCall) = buildJsonObject {
        put("id", call.id)
        put("name", call.name)
        put("arguments", call.arguments)
    }

    private fun call(json: JsonObject) =
        AssistantPart.ToolCall(json.getValue("id").jsonPrimitive.content, json.getValue("name").jsonPrimitive.content, json.getValue("arguments").jsonObject)

    /** A reply as a line keeps it: its stop, its parts and its usage. */
    fun response(response: ChatResponse): JsonObject = buildJsonObject {
        put("stop", response.stop.name)
        put("parts", JsonArray(response.message.parts.map(::assistantPart)))
        put("modelId", response.modelId)
        put("invalid", response.invalidToolCall?.kind?.name)
        put(
            "usage",
            buildJsonObject {
                put("input", response.usage.input)
                put("output", response.usage.output)
                put("cacheRead", response.usage.cacheRead)
                put("cacheWrite", response.usage.cacheWrite)
                put("reasoning", response.usage.reasoning)
            },
        )
    }

    private fun response(json: JsonObject): ChatResponse {
        val usage = json.getValue("usage").jsonObject
        fun count(name: String) = usage[name]?.jsonPrimitive?.long ?: 0L
        return ChatResponse(
            ChatMessage.Assistant(json.getValue("parts").jsonArray.map { assistantPart(it.jsonObject) }),
            StopReason.valueOf(json.getValue("stop").jsonPrimitive.content),
            Usage(count("input"), count("output"), count("cacheRead"), count("cacheWrite"), count("reasoning")),
            json.getValue("modelId").jsonPrimitive.content,
        )
    }

    private fun judge(judge: JudgeInputs): JsonObject = buildJsonObject {
        put("screen", JSON.encodeToJsonElement(ScreenSnapshot.serializer(), judge.screen))
        put("table", JSON.encodeToJsonElement(Table.serializer(), Table.of(judge.table)))
        put("appLabel", judge.appLabel)
        put("safety", JSON.encodeToJsonElement(TaskSafetyRecord.serializer(), TaskSafetyRecord.of(judge.safety)))
        put("webAddresses", JSON.encodeToJsonElement(WEB_ADDRESSES, judge.webAddresses))
    }

    private fun judge(json: JsonObject) = JudgeInputs(
        JSON.decodeFromJsonElement(ScreenSnapshot.serializer(), json.getValue("screen")),
        JSON.decodeFromJsonElement(Table.serializer(), json.getValue("table")).restore(),
        json["appLabel"]?.jsonPrimitive?.contentOrNull,
        JSON.decodeFromJsonElement(TaskSafetyRecord.serializer(), json.getValue("safety")).restore(),
        json["webAddresses"]?.let { JSON.decodeFromJsonElement(WEB_ADDRESSES, it) }.orEmpty(),
    )

    private fun sha256(text: String): String = MessageDigest.getInstance("SHA-256").digest(text.toByteArray()).joinToString("") { "%02x".format(it) }

    // A run's effective settings without the emergency check, which is the device's own.
    @Serializable
    private data class Settings(
        val safety: SafetySettings,
        val agentFreeAdded: Set<String>,
        val agentFreeRemoved: Set<String>,
        val phonePackages: Set<String>,
        val selfChatAliases: Map<String, String>,
        val datamarking: Boolean,
        val dataTools: Boolean,
        // A record from before 1.4.0 has none, and its round had no web access.
        val network: NetworkAccess = NetworkAccess.RESTRICTED,
        val webSearch: Boolean = false,
        // A record from before 1.5.0 has none, and its round had no file tools.
        val allFiles: Boolean = false,
    ) {
        fun restore(emergency: EmergencyNumbers) = AgentSettings(safety, AgentFreeApps(agentFreeAdded, agentFreeRemoved), emergency, phonePackages, selfChatAliases, datamarking, dataTools, network, webSearch, allFiles)

        companion object {
            fun of(settings: AgentSettings) =
                Settings(settings.safety, settings.agentFree.added, settings.agentFree.removed, settings.phonePackages, settings.selfChatAliases, settings.datamarking, settings.dataTools, settings.network, settings.webSearch, settings.allFiles)
        }
    }

    @Serializable
    private data class Entry(
        val number: Int,
        val key: String?,
        val label: String?,
        val shownLabel: String,
        val viewLabel: String?,
        val className: String?,
        val packageName: String?,
        val windowId: Int,
        val bounds: IntRect,
        val editable: Boolean,
        val password: Boolean,
        val checkable: Boolean,
        val checked: Boolean,
        val scrollable: Boolean,
        val scrollAxis: ScrollAxis?,
        val ocr: Boolean,
        val content: Boolean,
        val redacted: Boolean,
        val slider: Boolean,
        val sliderPercent: Int?,
    ) {
        fun restore() = TableEntry(
            number, key, label, shownLabel, viewLabel, className, packageName, windowId, bounds, editable, password, checkable, checked, scrollable,
            scrollAxis, ocr, content, redacted, slider, sliderPercent,
        )

        companion object {
            fun of(e: TableEntry) = Entry(
                e.number, e.key, e.label, e.shownLabel, e.viewLabel, e.className, e.packageName, e.windowId, e.bounds, e.editable, e.password, e.checkable,
                e.checked, e.scrollable, e.scrollAxis, e.ocr, e.content, e.redacted, e.slider, e.sliderPercent,
            )
        }
    }

    @Serializable
    private data class Table(val entries: List<Entry>, val redactedBounds: List<IntRect>, val frontWindowId: Int?) {
        fun restore() = ObservationTable(entries.map(Entry::restore), redactedBounds, frontWindowId)

        companion object {
            fun of(table: ObservationTable) = Table(table.entries.map(Entry::of), table.redactedBounds, table.frontWindowId)
        }
    }

    // The audit's evidence; its screenshot is its size only, so a replay sends none. A record from before the audit left out
    // the agent's checklist still has it, which the reader ignores.
    @Serializable
    private data class Evidence(
        val words: String,
        val newest: String,
        val screens: List<Screen>,
        val data: List<String>,
        val answer: String,
        val summary: String,
        val imageBytes: Int?,
        val steps: List<String>,
        val today: String? = null,
        val earlier: String? = null,
        val facts: String? = null,
    ) {
        @Serializable
        data class Screen(val app: String, val step: Int, val text: String)

        fun restore() = AuditEvidence(
            words, newest, screens.map { ResultScreen(it.app, it.step, it.text) }, data, answer, summary, image = null, steps = steps, today = today, earlier = earlier, facts = facts,
        )

        companion object {
            fun of(e: AuditEvidence) = Evidence(
                e.words, e.newest, e.screens.map { Screen(it.app, it.step, it.text) }, e.data, e.answer, e.summary, e.image?.bytes?.size, e.steps, e.today, e.earlier, e.facts,
            )
        }
    }
}
