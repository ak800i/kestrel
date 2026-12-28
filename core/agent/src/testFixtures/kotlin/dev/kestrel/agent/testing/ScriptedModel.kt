package dev.kestrel.agent.testing

import dev.kestrel.agent.guidance.GuidanceText
import dev.kestrel.agent.loop.CompletionAudits
import dev.kestrel.agent.loop.RequestTokens
import dev.kestrel.agent.loop.VisionParses
import dev.kestrel.agent.observe.Quoting
import dev.kestrel.agent.port.ModelInfo
import dev.kestrel.agent.port.ModelPort
import dev.kestrel.agent.port.RoleModel
import dev.kestrel.providers.chat.AssistantPart
import dev.kestrel.providers.chat.ChatMessage
import dev.kestrel.providers.chat.ChatRequest
import dev.kestrel.providers.chat.ChatResponse
import dev.kestrel.providers.chat.InvalidKind
import dev.kestrel.providers.chat.InvalidToolCall
import dev.kestrel.providers.chat.Part
import dev.kestrel.providers.chat.ReasoningState
import dev.kestrel.providers.chat.RequestStyle
import dev.kestrel.providers.chat.StopReason
import dev.kestrel.providers.chat.Usage
import dev.kestrel.providers.client.PricedResponse
import dev.kestrel.providers.cost.Cost
import dev.kestrel.providers.http.ProviderError
import dev.kestrel.providers.http.ProviderException
import dev.kestrel.providers.profiles.ModelRole
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

/**
 * A model that follows a script (design D27 and D28): the JVM tests and `:app`'s debug hook `agent-script` use it, so no
 * test and no dry run calls a provider. Each reply of [replies] is one JSON object:
 * - `{"tool": "tap", "target": {"label": "Send", "class": "Button"}, "arguments": {"reason": "…", "category": "sending"}}`:
 *   one call; a `target` names an element of the newest observation by its label (and optionally a part of its class),
 *   which the script resolves to the element's number, so that scripts survive changes of numbering; it may also be a
 *   number, and a `target` inside the arguments (`finish`'s evidence) is resolved the same way;
 * - `{"calls": [ {…}, {…} ]}`: several calls in one reply;
 * - `{"text": "…"}`: text without a call;
 * - `{"invalid": "UNKNOWN_TOOL"}`: a call that the adapter could not use (an `InvalidKind`), with `"raw": "…"` as its raw text
 *   when a test needs one (plan 8A), else `scripted`;
 * - `{"thinking": "…", …}`: the reply also holds that signed thinking of Claude's;
 * - `{"stop": "MAX_TOKENS", …}` or `"FILTERED"` with or without calls: a cut reply;
 * - `{"error": "Timeout"}`, `{"error": "BadRequest", "toolChoice": true}`, `{"error": "ServerError", "status": 503}`,
 *   `{"error": "RateLimited"}`, `{"error": "Unreachable"}`, `{"error": "Malformed"}`, `{"error": "QuotaOrPolicy"}`:
 *   the call throws that provider error.
 * - `{"audit": "rejected", "reason": "…", "missing": ["…"]}`, `{"audit": "accepted"}` or `{"audit": "error", "error": "Timeout"}`:
 *   the verdict of the next completion audit (plan 9B, Task 11), which answers an audit's request only; an audit's request
 *   that the script does not name is accepted at no cost and takes no reply.
 * - `{"parse": [{"text": "…", "role": "button", "box": [l, t, r, b]}]}` or `{"parse": "error", "error": "Timeout"}`: the next vision
 *   parse's elements (plan 9B, Task 10), which answer a parse's request only; a parse that the script does not name finds
 *   no element at no cost and takes no reply.
 * Any reply may carry `"credits": 0.5` (the default is 0.1), and `"requires": ["…"]` or `"refuses": ["…"]`: texts that its
 * request must hold, or must not hold, in its context, the owner's messages or the tools' results, so that a dry run
 * checks what reached the model (plan 7G; design 15.3 of sub-project 7). A reply whose request does not match fails the
 * task with [MISMATCH], which names no text. When the script is used up, the model fails the task with [USED_UP].
 * The model refuses a script with a key that it does not know, or with a `requires` or `refuses` that is not a list of
 * texts, when it is made (an [InvalidScript] that names the reply and the key, never a text), so that a typo stops a dry
 * run before it starts rather than letting its check pass without checking. It reads a request's texts as a model does,
 * with each datamarking mark as a space (design D13 of sub-project 6), for its targets and for `requires` and `refuses`.
 * A numeric edge in a required or refused text matches a complete number, so that 15 minutes cannot stand in for 5.
 * A read-only wait or scroll with `untilShown: {labels: [...], limit: N}` navigates by the latest screen, not by
 * history. It issues at most N calls of that tool, waiting for a changed viewport between scrolls. Its labels
 * never go into the calls. `finish` evidence can cite an actual earlier step with `{"step":{"back":1}}`.
 * When the gate before a tool kind held the model's call (its result starts with [GuidanceText.NOT_YET]; spec 22.5.3), the
 * model gives the same reply again, once, as a model that read the owner's instructions calls again, without taking a
 * reply from the script or checking its `requires` again (plan 8C). Its usage is its request's tokens by
 * [RequestTokens.of], of which the cache served [RequestTokens.cached] after the last request that the same role answered
 * (each role is its own model, with its own cache, and a call that throws fills none), and its reply's tokens by the same
 * count, so that a run's tokens follow what its requests hold (plan 9A, Task 4). toString prints only counts.
 */
class ScriptedModel(
    replies: List<JsonObject>,
    override val model: ModelInfo = INFO,
) : ModelPort {
    private val script = ArrayDeque(replies)

    // The newest reply, and whether it was given again after the gate, so that the model never repeats a repeat.
    private var last: JsonObject? = null
    private var repeated = false
    private var attempts = 0
    private var settling = false

    init {
        replies.forEachIndexed(::validate)
    }
    private val recorded = mutableListOf<Pair<ModelRole, ChatRequest>>()

    // Each role's last answered request, whose cached prefix its next request reads.
    private val answered = mutableMapOf<ModelRole, ChatRequest>()

    /** The run's requests for its steps, in order; the completion audits' are [audits] and the vision parses' [parses]. */
    val requests: List<ChatRequest> get() = recorded.filterNot { aside(it.second) }.map { it.second }
    val roles: List<ModelRole> get() = recorded.filterNot { aside(it.second) }.map { it.first }

    /** The vision parses' requests (plan 9B, Task 10), in order. */
    val parses: List<ChatRequest> get() = recorded.filter { VisionParses.isParse(it.second) }.map { it.second }
    val parseRoles: List<ModelRole> get() = recorded.filter { VisionParses.isParse(it.second) }.map { it.first }

    /** Whether [request] goes beside the run's steps, a completion audit's or a vision parse's, which [requests] leaves out. */
    fun aside(request: ChatRequest): Boolean = CompletionAudits.isAudit(request) || VisionParses.isParse(request)

    /** The completion audits' requests (plan 9B, Task 11), in order, and the roles that answered them. */
    val audits: List<ChatRequest> get() = recorded.filter { CompletionAudits.isAudit(it.second) }.map { it.second }
    val auditRoles: List<ModelRole> get() = recorded.filter { CompletionAudits.isAudit(it.second) }.map { it.first }
    val left: Int get() = script.size

    override suspend fun call(role: ModelRole, request: ChatRequest, step: Int): PricedResponse {
        recorded += role to request
        if (CompletionAudits.isAudit(request)) return audit(role, request)
        if (VisionParses.isParse(request)) return parse(role, request)
        val again = !repeated && gated(request)
        val reply = last?.takeIf { again } ?: next(request)
        repeated = again && last != null
        last = reply
        reply["error"]?.jsonPrimitive?.contentOrNull?.let { throw ProviderException(error(it, reply)) }
        val credits = reply["credits"]?.jsonPrimitive?.doubleOrNull ?: DEFAULT_CREDITS
        val parts = mutableListOf<AssistantPart>()
        reply["thinking"]?.let { parts += AssistantPart.Reasoning(ReasoningState(RequestStyle.ANTHROPIC, model.providerId, model.lightweight.id, it)) }
        reply["text"]?.jsonPrimitive?.contentOrNull?.let { parts += AssistantPart.Text(it) }
        val calls = (reply["calls"] as? JsonArray)?.map { it.jsonObject } ?: listOfNotNull(reply.takeIf { "tool" in it })
        calls.forEachIndexed { index, call -> parts += call(call, request, "call-${recorded.size}-${index + 1}", step) }
        val invalid = reply["invalid"]?.jsonPrimitive?.contentOrNull?.let { InvalidToolCall(InvalidKind.valueOf(it), reply["raw"]?.jsonPrimitive?.contentOrNull ?: "scripted") }
        val stop = reply["stop"]?.jsonPrimitive?.contentOrNull?.let { StopReason.valueOf(it) }
            ?: if (parts.any { it is AssistantPart.ToolCall }) StopReason.TOOL_CALL else StopReason.END
        val id = if (role == ModelRole.LIGHTWEIGHT) model.lightweight.id else model.versatile.id
        val message = ChatMessage.Assistant(parts)
        val cached = RequestTokens.cached(answered[role], request).toLong()
        val usage = Usage(input = RequestTokens.of(request) - cached, output = RequestTokens.of(message).toLong(), cacheRead = cached)
        answered[role] = request
        val response = ChatResponse(message, stop, usage, id, invalid)
        return PricedResponse(response, Cost(credits / 100, credits, estimated = false, priceKnown = true, planUsage = false), RequestStyle.CHAT_COMPLETIONS)
    }

    // The completion audit's request (plan 9B, Task 11): the script's next reply when it is an audit's, else the verdict
    // accepted at no cost, so that a script names only the audits that its test is about.
    private fun audit(role: ModelRole, request: ChatRequest): PricedResponse {
        val scripted = script.firstOrNull()?.takeIf { AUDIT in it }?.also { script.removeFirst() }
        val verdict = scripted?.get(AUDIT)?.jsonPrimitive?.content ?: ACCEPTED
        if (verdict == ERROR) throw ProviderException(error(scripted!!["error"]!!.jsonPrimitive.content, scripted))
        val arguments = buildJsonObject {
            put("verdict", verdict)
            put("reason", scripted?.get("reason")?.jsonPrimitive?.contentOrNull ?: "")
            scripted?.get("missing")?.let { put("missing", it) }
        }
        val message = ChatMessage.Assistant(listOf(AssistantPart.ToolCall("audit-${recorded.size}", CompletionAudits.TOOL, arguments)))
        val credits = if (scripted == null) 0.0 else scripted["credits"]?.jsonPrimitive?.doubleOrNull ?: DEFAULT_CREDITS
        val id = if (role == ModelRole.LIGHTWEIGHT) model.lightweight.id else model.versatile.id
        val usage = Usage(input = RequestTokens.of(request).toLong(), output = RequestTokens.of(message).toLong())
        val response = ChatResponse(message, StopReason.TOOL_CALL, usage, id, null)
        return PricedResponse(response, Cost(credits / 100, credits, estimated = false, priceKnown = true, planUsage = false), RequestStyle.CHAT_COMPLETIONS)
    }

    // The vision parse's request (plan 9B, Task 10): the script's next reply when it is a parse's, with its elements or the
    // provider's error that it throws, else no element at no cost.
    private fun parse(role: ModelRole, request: ChatRequest): PricedResponse {
        val scripted = script.firstOrNull()?.takeIf { PARSE in it }?.also { script.removeFirst() }
        if (scripted?.get(PARSE) is JsonPrimitive) throw ProviderException(error(scripted["error"]!!.jsonPrimitive.content, scripted))
        val arguments = buildJsonObject { put("elements", scripted?.get(PARSE) ?: JsonArray(emptyList())) }
        val message = ChatMessage.Assistant(listOf(AssistantPart.ToolCall("parse-${recorded.size}", VisionParses.TOOL, arguments)))
        val credits = if (scripted == null) 0.0 else scripted["credits"]?.jsonPrimitive?.doubleOrNull ?: DEFAULT_CREDITS
        val id = if (role == ModelRole.LIGHTWEIGHT) model.lightweight.id else model.versatile.id
        val usage = Usage(input = RequestTokens.of(request).toLong(), output = RequestTokens.of(message).toLong())
        val stop = scripted?.get("stop")?.jsonPrimitive?.contentOrNull?.let { StopReason.valueOf(it) } ?: StopReason.TOOL_CALL
        return PricedResponse(ChatResponse(message, stop, usage, id, null), Cost(credits / 100, credits, estimated = false, priceKnown = true, planUsage = false), RequestStyle.CHAT_COMPLETIONS)
    }

    /** [reply] when [request] holds each of its `requires` and none of its `refuses`, else a fail call with [MISMATCH]. */
    private fun matching(reply: JsonObject, request: ChatRequest): JsonObject {
        val texts = (listOfNotNull(request.context) + texts(request)).map { read(it) }
        fun named(key: String): List<String> = (reply[key] as? JsonArray).orEmpty().map { it.jsonPrimitive.content }
        return if (named("requires").all { held(texts, it) } && named("refuses").none { held(texts, it) }) reply else fail(MISMATCH)
    }

    private fun held(texts: List<String>, text: String): Boolean {
        val left = text.firstOrNull()?.isDigit() == true
        val right = text.lastOrNull()?.isDigit() == true
        if (!left && !right) return texts.any { text in it }
        val pattern = Regex((if (left) """(?<!\p{Nd})""" else "") + Regex.escape(text) + (if (right) """(?!\p{Nd})""" else ""))
        return texts.any(pattern::containsMatchIn)
    }

    private fun next(request: ChatRequest): JsonObject {
        while (script.isNotEmpty()) {
            val reply = script.first()
            // An audit's verdict and a parse's elements answer only their own requests.
            if (AUDIT in reply || PARSE in reply) return fail(MISMATCH)
            val seek = reply["untilShown"]?.jsonObject ?: return matching(script.removeFirst(), request)
            val recent = request.messages.takeLastWhile { it !is ChatMessage.Assistant }
            val newest = texts(request.copy(messages = recent)).lastOrNull().orEmpty()
            val labels = LINE.findAll(newest).map { read(unescape(it.groupValues[3])) }.toList()
            if (seek.getValue("labels").jsonArray.all { held(labels, it.jsonPrimitive.content) }) {
                script.removeFirst()
                attempts = 0
                settling = false
                continue
            }
            if (settling) {
                settling = false
                return SETTLE
            }
            if (attempts >= seek.getValue("limit").jsonPrimitive.intOrNull!!) return fail("The expected screen did not appear.")
            attempts++
            settling = reply["tool"]?.jsonPrimitive?.content == "scroll"
            return reply
        }
        return fail(USED_UP)
    }

    // Whether a result after the model's last reply is the gate's: its result line, at the start of the result, says that the
    // call did not run and that its kind's guidance came instead. A screen's or a file's text further on never counts.
    private fun gated(request: ChatRequest): Boolean = request.messages.takeLastWhile { it !is ChatMessage.Assistant }
        .any { it is ChatMessage.ToolResult && GATE.containsMatchIn(it.text) }

    // A key that the model does not read, such as a misspelled "require", or texts that are not a list of texts would make a
    // reply's check pass without checking anything.
    private fun validate(index: Int, reply: JsonObject) {
        val unknown = reply.keys - KEYS
        if (unknown.isNotEmpty()) {
            throw InvalidScript(index + 1, unknown.sorted(), "Reply ${index + 1} of the script has keys that the scripted model does not know: ${unknown.sorted().joinToString()}.")
        }
        for (key in TEXT_LISTS) {
            val value = reply[key] ?: continue
            if (value !is JsonArray || !value.all { it is JsonPrimitive && it.isString }) {
                throw InvalidScript(index + 1, listOf(key), "Reply ${index + 1} of the script has a \"$key\" that is not a list of texts.")
            }
        }
        if ("untilShown" in reply) {
            val seek = reply["untilShown"] as? JsonObject
            val labels = seek?.get("labels") as? JsonArray
            val limit = seek?.get("limit") as? JsonPrimitive
            if ((reply["tool"] as? JsonPrimitive)?.content !in setOf("wait", "scroll") ||
                (reply.keys - setOf("tool", "arguments", "untilShown")).isNotEmpty() || seek?.keys != setOf("labels", "limit") ||
                labels.isNullOrEmpty() || labels.any { it !is JsonPrimitive || !it.isString || it.content.isBlank() } ||
                limit == null || limit.isString || (limit.intOrNull ?: 0) !in 1..8
            ) {
                throw InvalidScript(index + 1, listOf("untilShown"), "Reply ${index + 1} needs a bounded wait or scroll for nonempty screen labels.")
            }
        }
    }

    private fun fail(reason: String): JsonObject = buildJsonObject {
        put("tool", "fail")
        put("arguments", buildJsonObject { put("reason", reason) })
    }

    private fun call(call: JsonObject, request: ChatRequest, id: String, step: Int): AssistantPart.ToolCall {
        val arguments = (call["arguments"] as? JsonObject)?.toMutableMap() ?: mutableMapOf()
        call["target"]?.let { arguments["target"] = it }
        if (call["tool"]?.jsonPrimitive?.content == "finish" && arguments["evidence"] is JsonArray) {
            arguments["evidence"] = JsonArray(
                arguments.getValue("evidence").jsonArray.map { item ->
                    val back = (item as? JsonObject)?.get("step") as? JsonObject ?: return@map item
                    val count = (back["back"] as? JsonPrimitive)?.intOrNull
                    require(back.keys == setOf("back") && count != null && count in 1 until step) { "A relative step must refer to an earlier step." }
                    JsonObject(item + ("step" to JsonPrimitive(step - count)))
                },
            )
        }
        return AssistantPart.ToolCall(id, call["tool"]!!.jsonPrimitive.content, resolveAll(JsonObject(arguments), request) as JsonObject)
    }

    // Every "target" (and `repeat`'s "list") that names an element by its label, also inside finish's evidence, becomes the element's number.
    private fun resolveAll(element: JsonElement, request: ChatRequest): JsonElement = when (element) {
        is JsonObject -> JsonObject(
            element.mapValues { (key, value) ->
                if (key in TARGETS && value is JsonObject) JsonPrimitive(resolve(value, request)) else resolveAll(value, request)
            },
        )
        is JsonArray -> JsonArray(element.map { resolveAll(it, request) })
        else -> element
    }

    /**
     * The number of the newest observation's element whose label is the target's `label`, or holds its `contains` without
     * letter case (plan 6B: a real app's row joins several texts into one label), and whose class holds `class`.
     */
    private fun resolve(target: JsonObject, request: ChatRequest): Int {
        val label = target["label"]?.jsonPrimitive?.contentOrNull
        val contains = target["contains"]?.jsonPrimitive?.contentOrNull
        require((label == null) != (contains == null)) { "A script's target needs a label or a part of one" }
        val className = target["class"]?.jsonPrimitive?.contentOrNull
        for (text in texts(request).asReversed()) {
            val lines = LINE.findAll(text).toList()
            if (lines.isEmpty()) continue
            val line = lines.firstOrNull { match ->
                val shown = read(unescape(match.groupValues[3]))
                (if (label != null) shown == label else shown.contains(contains!!, ignoreCase = true)) &&
                    (className == null || match.groupValues[2].contains(className, ignoreCase = true))
            } ?: throw IllegalStateException("The newest observation has no element for the script's target")
            return line.groupValues[1].toInt()
        }
        throw IllegalStateException("The request has no observation")
    }

    private fun texts(request: ChatRequest): List<String> = request.messages.mapNotNull { message ->
        when (message) {
            is ChatMessage.ToolResult -> message.text
            is ChatMessage.User -> message.parts.filterIsInstance<Part.Text>().joinToString("\n") { it.text }
            is ChatMessage.Assistant -> null
        }
    }

    private fun error(name: String, reply: JsonObject): ProviderError {
        val status = reply["status"]?.jsonPrimitive?.intOrNull
        return when (name) {
            "Timeout" -> ProviderError.Timeout
            "Unreachable" -> ProviderError.Unreachable
            "Malformed" -> ProviderError.Malformed
            "Unauthorized" -> ProviderError.Unauthorized
            "NotAllowed" -> ProviderError.NotAllowed
            "RateLimited" -> ProviderError.RateLimited(null)
            "ServerError" -> ProviderError.ServerError(status ?: 500)
            "QuotaOrPolicy" -> ProviderError.QuotaOrPolicy(status ?: 402)
            "BadRequest" -> ProviderError.BadRequest(status ?: 400, null, reply["toolChoice"]?.jsonPrimitive?.booleanOrNull ?: false)
            else -> throw IllegalArgumentException("Unknown error in the script")
        }
    }

    override fun toString(): String = "ScriptedModel(left=${script.size}, calls=${recorded.size})"

    companion object {
        const val DEFAULT_CREDITS = 0.1

        /** The reason of the fail call that ends the task when the script is used up. */
        const val USED_UP = "The script has no more replies."

        /** The reason of the fail call that replaces a reply whose request lacks a text that it requires, or holds one that it refuses. */
        const val MISMATCH = "The request did not match the script."

        // The keys of a reply that [call] and [matching] read.
        private val KEYS = setOf(
            "tool", "target", "arguments", "calls", "text", "thinking", "invalid", "raw", "stop", "error", "status", "toolChoice", "credits", "requires", "refuses", "untilShown",
            "audit", "reason", "missing", "parse",
        )

        // A vision parse's scripted elements (plan 9B, Task 10), each `{"text", "role", "box"}`, or "error" with an "error".
        private const val PARSE = "parse"

        // A completion audit's scripted verdict (plan 9B, Task 11): accepted, rejected with its reason and missing values, or
        // error with the provider's error that the audit's call throws.
        private const val AUDIT = "audit"
        private const val ACCEPTED = "accepted"
        private const val ERROR = "error"
        private val SETTLE = call("wait", arguments = arrayOf("seconds" to 2, "reason" to "let the list settle"))

        // The gate's result line, `StepResult.line`'s form with `GuidanceText.notYet`'s words, only at a result's start.
        private val GATE = Regex("^Result \\(step \\d+\\): " + Regex.escape(GuidanceText.NOT_YET))
        private val TEXT_LISTS = listOf("requires", "refuses")

        // The arguments that name an element of the newest observation: a target, and `repeat`'s list (plan 9B, Task 15).
        private val TARGETS = setOf("target", "list")
        private val LINE = Regex("""(?m)^\[(\d+)]\*?\s+(\S+)\s+(?:hint |id |password |OCR )?"((?:[^"\\]|\\.)*)"""")

        val INFO = ModelInfo(
            providerName = "Scripted",
            providerId = "scripted",
            countsCredits = true,
            localOllama = false,
            lightweight = RoleModel("Scripted light", "scripted-light", RequestStyle.CHAT_COMPLETIONS, 128_000, takesImages = false, signedThinking = false),
            versatile = RoleModel("Scripted versatile", "scripted-versatile", RequestStyle.CHAT_COMPLETIONS, 128_000, takesImages = true, signedThinking = false),
        )

        /** A script in its JSON form: `{"replies": [ … ]}`. */
        fun fromJson(text: String, model: ModelInfo = INFO): ScriptedModel =
            ScriptedModel(Json.parseToJsonElement(text).jsonObject["replies"]!!.jsonArray.map { it.jsonObject }, model)

        /** One reply with one call, for the Kotlin tests. */
        fun call(tool: String, label: String? = null, className: String? = null, credits: Double? = null, vararg arguments: Pair<String, Any?>): JsonObject =
            buildJsonObject {
                put("tool", tool)
                if (label != null) put("target", buildJsonObject { put("label", label); if (className != null) put("class", className) })
                put("arguments", JsonObject(arguments.associate { (key, value) -> key to json(value) }))
                if (credits != null) put("credits", credits)
            }

        fun json(value: Any?): JsonElement = when (value) {
            null -> kotlinx.serialization.json.JsonNull
            is JsonElement -> value
            is String -> JsonPrimitive(value)
            is Number -> JsonPrimitive(value)
            is Boolean -> JsonPrimitive(value)
            is List<*> -> JsonArray(value.map(::json))
            is Map<*, *> -> JsonObject(value.entries.associate { (key, item) -> key.toString() to json(item) })
            else -> throw IllegalArgumentException("Not a JSON value")
        }

        private fun unescape(text: String): String = text.replace("\\\"", "\"").replace("\\\\", "\\")

        /** [text] as a model reads it: datamarking's marks as spaces. */
        private fun read(text: String): String = text.replace(Quoting.MARK, ' ')
    }
}

/**
 * A script that the scripted model refuses (plan 7G): reply number [reply], counted from 1, has [keys] in a form that the
 * model does not read. Its message names only the reply's number and the keys, never a text of the script, so that a hook
 * may pass it on.
 */
class InvalidScript(val reply: Int, val keys: List<String>, message: String) : IllegalArgumentException(message)
