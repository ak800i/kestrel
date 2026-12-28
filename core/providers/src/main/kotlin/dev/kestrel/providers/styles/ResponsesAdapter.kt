package dev.kestrel.providers.styles

import dev.kestrel.providers.catalog.CatalogLoader
import dev.kestrel.providers.chat.AssistantPart
import dev.kestrel.providers.chat.ChatAdapter
import dev.kestrel.providers.chat.ChatMessage
import dev.kestrel.providers.chat.ChatRequest
import dev.kestrel.providers.chat.ChatRequests
import dev.kestrel.providers.chat.ChatResponse
import dev.kestrel.providers.chat.ModelTarget
import dev.kestrel.providers.chat.Part
import dev.kestrel.providers.chat.ReasoningState
import dev.kestrel.providers.chat.RequestStyle
import dev.kestrel.providers.chat.ToolChoice
import dev.kestrel.providers.http.ProviderError
import dev.kestrel.providers.http.ProviderException
import dev.kestrel.providers.http.ProviderHttp
import dev.kestrel.providers.styles.Wire.arr
import dev.kestrel.providers.styles.Wire.obj
import dev.kestrel.providers.styles.Wire.objects
import dev.kestrel.providers.styles.Wire.str
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonArrayBuilder
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

/**
 * OpenAI's Responses style (spec 10.3, design D4, D5, D6 and D17), used by OpenAI's API keys, the ChatGPT plan, xAI,
 * Meta, Copilot's GPT models, Mantle's GPT models and Azure's GPT deployments. Requests send `store: false` and ask for
 * the encrypted reasoning, which goes back unchanged (without its `id`) to the same provider and model. The reply comes
 * from the stream's `response.completed` (its `output_item.done` items by their `output_index` when the final event has no
 * output, or else its text deltas); `response.incomplete` is a reply that stopped early, and a final response whose status
 * is `failed` fails with its error. A 400 with `invalid_encrypted_content` or `thinking_signature_invalid` is sent once
 * more without reasoning items, when the request sent any.
 *
 * With [dev.kestrel.providers.chat.StyleOptions.chatgptPlan] the request follows the ChatGPT plan's preview limits (OpenAI's
 * "Preview limitations", research r46): `instructions`, `input` as an array, `store: false`, `stream: true`, none of the
 * fields that the preview rejects, and Kestrel's function tools in one namespace `kestrel`. Its error codes map as design
 * D17 says, inside the stream and before it, and every 429 is QuotaOrPolicy, because a plan's limit does not end within a
 * retry.
 *
 * [azure] is set by the Azure adapter for an Azure OpenAI endpoint: Azure OpenAI's Responses API gives a GPT-6
 * deployment OpenClaw's generic efforts ([Wire.effort]'s `azureResponses`); Microsoft Foundry's other hosts do not set it.
 */
internal class ResponsesAdapter(private val http: ProviderHttp, private val azure: Boolean = false) : ChatAdapter {
    override suspend fun complete(request: ChatRequest, target: ModelTarget): ChatResponse {
        ChatRequests.check(request)
        return try {
            send(request, target)
        } catch (e: ProviderException) {
            val error = e.error
            val stale = error is ProviderError.BadRequest && error.status == 400 && error.code in STALE_REASONING
            if (stale && sendsReasoning(request, target)) send(withoutReasoning(request), target) else throw e
        }
    }

    private suspend fun send(request: ChatRequest, target: ModelTarget): ChatResponse {
        val plan = target.options.chatgptPlan
        val stream = plan || target.options.stream != false
        val url = target.endpoint("responses")
        val events = ResponsesEvents(target)
        try {
            val post = Wire.post(url, body(request, target, stream), target, request, stream)
            if (stream) {
                http.stream(post, target.auth) { event ->
                    // OpenAI's SDK ignores a closing `data: [DONE]`, which some servers send after response.completed.
                    if (event.data.trim() != "[DONE]") events.event(Wire.parse(event.data), event.event)
                }
            } else {
                events.final(Wire.parse(http.send(post, target.auth).text()))
            }
        } catch (e: ProviderException) {
            if (!plan) throw e
            val error = e.error
            throw ProviderException(
                when (error) {
                    is ProviderError.RateLimited -> ProviderError.QuotaOrPolicy(429, error.code)
                    is ProviderError.QuotaOrPolicy -> planError(error.code, target) ?: error
                    is ProviderError.BadRequest -> planError(error.code, target) ?: error
                    else -> error
                },
            )
        }
        return answer(events, request, target)
    }

    private fun body(request: ChatRequest, target: ModelTarget, stream: Boolean): JsonObject = buildJsonObject {
        val plan = target.options.chatgptPlan
        val compat = target.model.compat
        val tools = request.tools.isNotEmpty() && compat.supportsTools != false
        put("model", target.sentModelId)
        if (plan && request.system.isNotEmpty()) put("instructions", request.system)
        put("input", input(request, target, tools))
        if (tools) {
            val functions = buildJsonArray {
                for (tool in request.tools) {
                    addJsonObject {
                        put("type", "function")
                        put("name", tool.name)
                        put("description", tool.description)
                        put("parameters", tool.parameters)
                        if (compat.supportsStrictMode != false) put("strict", false)
                    }
                }
            }
            if (plan) {
                putJsonArray("tools") {
                    addJsonObject {
                        put("type", "namespace")
                        put("name", NAMESPACE)
                        put("description", "Kestrel's phone actions.")
                        put("tools", functions)
                    }
                }
            } else {
                put("tools", functions)
            }
            put(
                "tool_choice",
                when (request.toolChoice) {
                    ToolChoice.AUTO -> "auto"
                    ToolChoice.REQUIRED -> "required"
                    ToolChoice.NONE -> "none"
                },
            )
            put("parallel_tool_calls", false)
        }
        val level = Wire.level(request, target.model, compat)
        val effort = level?.let { Wire.effort(it, target.model, compat, azureResponses = azure) }
        if (effort != null) putJsonObject("reasoning") { put("effort", effort) }
        if (!plan) {
            put("max_output_tokens", request.maxOutputTokens)
            if (request.temperature != null && compat.supportsTemperature != false) put("temperature", request.temperature)
            val cacheKey = request.cacheKey
            if (cacheKey != null && target.providerId == "openai" && compat.supportsPromptCacheKey != false) put("prompt_cache_key", cacheKey)
        }
        put("store", false)
        if (explicit(request, target)) putJsonObject("prompt_cache_options") { put("mode", "explicit") }
        // OpenAI refuses this include for a model that does not reason ("Encrypted content is not supported with this model").
        if (target.model.reasoning || plan) putJsonArray("include") { add(JsonPrimitive("reasoning.encrypted_content")) }
        put("stream", stream)
    }

    /**
     * The system prompt, the per-task context and the messages (design D5 of sub-project 5). OpenAI's own models take
     * the context as a `developer` item, and from GPT-5.6 on the system prompt too, because their top-level
     * `instructions` are billed uncached (research r51); the ChatGPT plan keeps `instructions` for the system prompt, and
     * the other targets get `system` items. In Copilot's explicit mode the system prompt, the context and message
     * `cacheAfter` carry `prompt_cache_breakpoint`, in the shape that VS Code's client sends: OpenAI writes cache entries
     * only at breakpoints, so the one on the system prompt lets every task read the tools and the system prompt from the
     * cache, whatever its context.
     */
    private fun input(request: ChatRequest, target: ModelTarget, tools: Boolean): JsonArray = buildJsonArray {
        val plan = target.options.chatgptPlan
        val own = ownModel(target)
        val explicit = explicit(request, target)
        val context = request.context?.takeIf { it.isNotBlank() }
        if (!plan && request.system.isNotEmpty()) {
            add(instruction(if (own && newer(target)) "developer" else "system", request.system, explicit))
        }
        if (context != null) add(instruction(if (own) "developer" else "system", context, explicit))
        val markAt = request.cacheAfter.takeIf { explicit }
        for ((index, message) in request.messages.withIndex()) {
            val mark = index == markAt
            when (message) {
                is ChatMessage.User -> addJsonObject {
                    put("role", "user")
                    putJsonArray("content") {
                        message.parts.forEachIndexed { position, part ->
                            addJsonObject {
                                when (part) {
                                    is Part.Text -> {
                                        put("type", "input_text")
                                        put("text", part.text)
                                    }
                                    is Part.Image -> {
                                        put("type", "input_image")
                                        put("image_url", "data:${part.type.mime};base64,${Wire.base64(part.bytes)}")
                                    }
                                }
                                if (mark && position == message.parts.lastIndex) put("prompt_cache_breakpoint", BREAKPOINT)
                            }
                        }
                    }
                }
                is ChatMessage.Assistant -> assistant(message, target, tools)
                is ChatMessage.ToolResult -> if (tools) {
                    addJsonObject {
                        put("type", "function_call_output")
                        put("call_id", callId(message.callId))
                        if (mark) put("output", breakpointText(message.text)) else put("output", message.text)
                    }
                } else {
                    addJsonObject {
                        put("role", "user")
                        put("content", if (mark) breakpointText(Wire.resultText(message)) else plainText(Wire.resultText(message)))
                    }
                }
            }
        }
    }

    /** A system or developer item; with [breakpoint], its text is a content block that carries the breakpoint. */
    private fun instruction(role: String, text: String, breakpoint: Boolean): JsonObject = buildJsonObject {
        put("role", role)
        if (breakpoint) put("content", breakpointText(text)) else put("content", text)
    }

    private fun plainText(text: String): JsonArray = buildJsonArray {
        addJsonObject {
            put("type", "input_text")
            put("text", text)
        }
    }

    private fun breakpointText(text: String): JsonArray = buildJsonArray {
        addJsonObject {
            put("type", "input_text")
            put("text", text)
            put("prompt_cache_breakpoint", BREAKPOINT)
        }
    }

    /** OpenAI's own models, which take `developer` items: the ChatGPT plan, OpenAI's API, Azure OpenAI and Copilot. */
    private fun ownModel(target: ModelTarget): Boolean =
        target.options.chatgptPlan || azure || target.providerId == "openai" || target.providerId == CatalogLoader.COPILOT

    /** GPT-5.6 and later, by the sent ID or the catalog's ID (an Azure deployment's name can differ). */
    private fun newer(target: ModelTarget): Boolean = listOf(target.sentModelId, target.model.id).any { id ->
        val match = GPT_VERSION.find(id.lowercase()) ?: return@any false
        val major = match.groupValues[1].toInt()
        val minor = match.groupValues[2].toIntOrNull() ?: 0
        major > 5 || (major == 5 && minor >= 6)
    }

    /** Copilot's explicit cache mode, for the models that VS Code's client gives it (research r51) and while switched on. */
    private fun explicit(request: ChatRequest, target: ModelTarget): Boolean =
        request.cacheFields.responsesExplicit && target.providerId == CatalogLoader.COPILOT &&
            EXPLICIT_MODELS.containsMatchIn(target.sentModelId.lowercase())

    /**
     * The assistant's items in their order: its reasoning items, its text as one message, and its function calls. The
     * reasoning items go back only when the message also sends text or a call, because OpenAI refuses a reasoning item
     * without the item that followed it (a reply whose only call Kestrel left out keeps nothing else).
     */
    private fun JsonArrayBuilder.assistant(message: ChatMessage.Assistant, target: ModelTarget, tools: Boolean) {
        val text = Wire.assistantText(message, callsAsText = !tools)
        if (text.isNotEmpty() || (tools && message.toolCalls.isNotEmpty())) reasoningItems(message, target).forEach { add(it) }
        if (text.isNotEmpty()) {
            addJsonObject {
                put("type", "message")
                put("role", "assistant")
                putJsonArray("content") {
                    addJsonObject {
                        put("type", "output_text")
                        put("text", text)
                    }
                }
            }
        }
        if (tools) {
            for (call in message.toolCalls) {
                addJsonObject {
                    put("type", "function_call")
                    put("call_id", callId(call.id))
                    put("name", call.name)
                    if (target.options.chatgptPlan) put("namespace", NAMESPACE)
                    put("arguments", call.arguments.toString())
                }
            }
        }
    }

    /** The reasoning items that go back: only those of this style, provider and model. */
    private fun reasoningItems(message: ChatMessage.Assistant, target: ModelTarget): List<JsonObject> =
        message.parts.filterIsInstance<AssistantPart.Reasoning>().map { it.state }
            .filter { it.style == RequestStyle.RESPONSES && it.providerId == target.providerId && it.modelId == target.sentModelId }
            .mapNotNull { it.payload as? JsonObject }

    /** Whether the request sent any reasoning item, so that a resend without them would differ. */
    private fun sendsReasoning(request: ChatRequest, target: ModelTarget): Boolean =
        request.messages.any { it is ChatMessage.Assistant && reasoningItems(it, target).isNotEmpty() }

    private fun withoutReasoning(request: ChatRequest): ChatRequest =
        request.copy(
            messages = request.messages.map { message ->
                if (message is ChatMessage.Assistant) ChatMessage.Assistant(message.parts.filterNot { it is AssistantPart.Reasoning }) else message
            },
        )

    /** The [ChatResponse] of the reply that [events] gathered. */
    private fun answer(events: ResponsesEvents, request: ChatRequest, target: ModelTarget): ChatResponse {
        val reply = events.reply()
        val output = events.output()
        val builder = ReplyBuilder(request)
        val itemReasoning = mutableListOf<String>()
        for (item in output) {
            when (item.str("type")) {
                "reasoning" -> {
                    // As OpenClaw's Copilot replay keeps them: a non-empty encrypted content, a status that is absent
                    // or `completed`, and no null status.
                    val status = item["status"]
                    val usable = status == null || status is JsonNull || (status as? JsonPrimitive)?.content == "completed"
                    if (!item.str("encrypted_content").isNullOrEmpty() && usable) {
                        val payload = if (status is JsonNull) item - "id" - "status" else item - "id"
                        builder.reasoning(ReasoningState(RequestStyle.RESPONSES, target.providerId, target.sentModelId, JsonObject(payload)))
                    }
                    itemReasoning += (item.arr("summary").objects() + item.arr("content").objects()).mapNotNull { it.str("text") }
                }
                "message" -> for (content in item.arr("content").objects()) {
                    content.str("text")?.let(builder::text)
                    content.str("refusal")?.let(builder::text)
                }
                "function_call" -> {
                    val namespace = item.str("namespace")
                    val name = item.str("name").orEmpty()
                    builder.call(item.str("call_id") ?: item.str("id").orEmpty(), if (namespace == null || namespace == NAMESPACE) name else "$namespace.$name", item.str("arguments").orEmpty())
                }
            }
        }
        if (output.isEmpty()) builder.text(events.deltaText.toString())
        // The stream sends the reasoning both as deltas and in its items, so the summary and the estimate take it once,
        // each part as a text of its own, which the builder joins. A reasoning item's summary and text are plain beside
        // its encrypted content (spec 22.2.1; plan 8A).
        val reasoningTexts = if (events.deltaReasoning.isNotEmpty()) events.deltaReasoning.values.map { it.toString() } else itemReasoning
        reasoningTexts.forEach(builder::summary)
        val usage = events.usage() ?: Wire.estimate(request, builder.replyChars, reasoningTexts.sumOf { it.length }, target.model.reasoning)
        return builder.response(events.stop, usage, reply.str("model") ?: target.sentModelId)
    }

    companion object {
        const val NAMESPACE = "kestrel"

        private val STALE_REASONING = setOf("invalid_encrypted_content", "thinking_signature_invalid")

        private val GPT_VERSION = Regex("^gpt-(\\d+)(?:\\.(\\d+))?")

        /** VS Code's `modelSupportCacheBreakPoints`: GPT-5.6 and the GPT-6 family (research r51, source R11). */
        private val EXPLICIT_MODELS = Regex("^(?:gpt-5\\.6(?:-|$)|gpt-6)")

        private val BREAKPOINT = buildJsonObject { put("mode", "explicit") }

        /**
         * A call ID as OpenAI's Responses API accepts it (at most 64 characters, as OpenClaw's
         * `openai-responses-tool-call-id-shape.ts` shapes them): an ID that fits stays, any other is rewritten by
         * [Wire.toolUseId], so that a call and its result keep one ID.
         */
        private fun callId(id: String): String = Wire.toolUseId(id, Wire.OPENAI_ID_CHARS)

        /** The ChatGPT plan's error codes (design D17; OpenAI's "Errors and recovery", research r46), or null for another code. */
        fun planError(code: String?, target: ModelTarget): ProviderError? = when (code) {
            "subscription_sharing_usage_limit_exceeded" -> ProviderError.QuotaOrPolicy(429, code)
            "subscription_sharing_user_not_eligible", "subscription_sharing_route_not_supported",
            "chatpass_v2_scope_not_authorized", "chatpass_v2_invalid_authorization_context",
            -> ProviderError.QuotaOrPolicy(403, code)
            "subscription_sharing_invalid_user" -> ProviderError.SignInExpired(target.providerId)
            "subscription_sharing_usage_unavailable", "subscription_sharing_user_unavailable" -> ProviderError.ServerError(503)
            "subscription_sharing_unsupported_capability" -> ProviderError.BadRequest(400, code)
            else -> null
        }
    }
}
