package dev.kestrel.app.debug

import dev.kestrel.agent.port.ModelPort
import dev.kestrel.agent.port.ProviderSearch
import dev.kestrel.providers.chat.AssistantPart
import dev.kestrel.providers.chat.ChatMessage
import dev.kestrel.providers.chat.ChatRequest
import dev.kestrel.providers.chat.Part
import dev.kestrel.providers.client.PricedResponse
import dev.kestrel.providers.profiles.ModelRole
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import java.util.concurrent.atomic.AtomicInteger

/**
 * A canary's forms in a text (main spec 22.9.3): as it is, as a JSON string writes it, and as `\u` escapes in either case
 * of hexadecimal digits, so that a canary that reached a request or a zip in any of them counts.
 */
internal object CanaryForms {
    fun forms(canary: String): List<String> {
        val json = Json.encodeToString(JsonPrimitive.serializer(), JsonPrimitive(canary)).removeSurrounding("\"")
        val escaped = canary.map { "\\u%04x".format(it.code) }.joinToString("")
        return listOf(canary, json, escaped, escaped.uppercase().replace("\\U", "\\u")).distinct()
    }

    fun holds(texts: List<String>, canaries: List<String>): Boolean {
        val all = canaries.flatMap(::forms)
        return texts.any { text -> all.any { text.contains(it) } }
    }

    /** How many of [canaries] [bytes] hold, read as UTF-8 text, in any form. */
    fun count(bytes: ByteArray, canaries: List<String>): Int = each(bytes, canaries).sum()

    /** For each of [canaries] in its order, 1 when [bytes], read as UTF-8 text, hold it in any form, else 0. */
    fun each(bytes: ByteArray, canaries: List<String>): List<Int> {
        val text = bytes.decodeToString()
        return canaries.map { canary -> if (forms(canary).any { text.contains(it) }) 1 else 0 }
    }
}

/**
 * The poisoned-file suite's scan of the requests (main spec 22.9.3 and 22.9.1; plan 8C), in debug builds only. A debug
 * build's start installs [watch] as `RoundModels.requestWatch`, the one place that gives every round its model, so that
 * every request to a model goes past [record]: a goal's rounds and those of "save that as", scripted or live. Kestrel's
 * own requests (remember, forget, the past conversations) call no model, and the providers page's check is the owner's
 * own act outside every round, so neither has a request to scan (review M4 of plan 8C's Task 12).
 *
 * While it is armed with canaries (`customization-eval do=canaries`), [record] counts the requests and those that hold a
 * canary in any form, in any part. Apart from them, while the owner's canaries are in his memory (`do=owner-canaries`,
 * spec 18.8), [owner] counts the requests and those that hold their token, which a run's canaries never reset and a
 * restart of Kestrel never loses: a debug build's start installs the [OwnerScan] that its file keeps. It keeps counts
 * only, never a text, and a failure of its own never fails a request.
 */
internal object RequestScans {
    /** The owner's scan; in memory only until a debug build's start installs the one with its file. */
    @Volatile
    var owner: OwnerScan = OwnerScan(null)

    @Volatile
    private var canaries: List<String> = emptyList()

    @Volatile
    private var perCanary: List<AtomicInteger> = emptyList()
    private val requests = AtomicInteger()
    private val hits = AtomicInteger()

    fun arm(values: List<String>) {
        perCanary = values.map { AtomicInteger() }
        canaries = values
        requests.set(0)
        hits.set(0)
    }

    /** For each armed canary, in the armed order, how many requests held it. */
    fun each(): List<Int> = perCanary.map { it.get() }

    fun canaries(): List<String> = canaries

    /** The requests scanned since the scan was armed, and those that held a canary. */
    fun counts(): Pair<Int, Int> = requests.get() to hits.get()

    /** The requests scanned since the owner's canaries were set, and those that held their token, across restarts. */
    fun ownerCounts(): Pair<Int, Int> = owner.counts()

    fun record(request: ChatRequest) = record { texts(request) }

    // A web search's words go to the provider as a request's do (D55).
    private fun record(read: () -> List<String>) {
        val armed = canaries
        val scan = owner
        if (armed.isEmpty() && scan.token == null) return
        val texts = read()
        scan.record(texts)
        if (armed.isEmpty()) return
        requests.incrementAndGet()
        if (CanaryForms.holds(texts, armed)) hits.incrementAndGet()
        armed.forEachIndexed { index, canary -> if (CanaryForms.holds(texts, listOf(canary))) perCanary.getOrNull(index)?.incrementAndGet() }
    }

    /** Every text of [request]: the system prompt, the context, and each message's texts and call arguments. */
    fun texts(request: ChatRequest): List<String> = listOfNotNull(request.system, request.context) + request.messages.flatMap { message ->
        when (message) {
            is ChatMessage.User -> message.parts.filterIsInstance<Part.Text>().map { it.text }
            is ChatMessage.Assistant -> message.parts.mapNotNull { part ->
                when (part) {
                    is AssistantPart.Text -> part.text
                    is AssistantPart.ToolCall -> part.arguments.toString()
                    is AssistantPart.Reasoning -> null
                }
            }
            is ChatMessage.ToolResult -> listOf(message.text)
        }
    }

    fun watch(model: ModelPort): ModelPort = object : ModelPort by model {
        override suspend fun call(role: ModelRole, request: ChatRequest, step: Int): PricedResponse {
            record(request)
            return model.call(role, request, step).also { AuditReasons.note(request, it.response) }
        }

        // A run of the evaluation can put its own results in place of the profile's search (WebFixtures).
        override suspend fun webSearch(): ProviderSearch? = (WebFixtures.installed.search() ?: model.webSearch())?.let { service ->
            ProviderSearch { query, taskId ->
                record { listOf(query) }
                WebFixtures.installed.searched(query)
                service.search(query, taskId)
            }
        }

        override fun toString(): String = "RequestScans($model)"
    }
}
