package dev.kestrel.providers.styles

import dev.kestrel.providers.chat.ModelTarget
import dev.kestrel.providers.chat.StopReason
import dev.kestrel.providers.chat.Usage
import dev.kestrel.providers.http.ProviderError
import dev.kestrel.providers.http.ProviderException
import dev.kestrel.providers.styles.Wire.arr
import dev.kestrel.providers.styles.Wire.long
import dev.kestrel.providers.styles.Wire.obj
import dev.kestrel.providers.styles.Wire.objects
import dev.kestrel.providers.styles.Wire.str
import kotlinx.serialization.json.JsonObject

/** One reply of the Responses API, gathered from the stream's events or from one complete response object. */
internal class ResponsesEvents(private val target: ModelTarget) {
    private val items = mutableListOf<Pair<Int, JsonObject>>()
    private val limit = GatherLimit()
    private var response: JsonObject? = null

    val deltaText = StringBuilder()

    /** The reasoning's deltas by their part: its kind (a summary's or the reasoning's own text), its item and its index. */
    val deltaReasoning = LinkedHashMap<Triple<String, Long, Long>, StringBuilder>()

    var stop: StopReason = StopReason.END
        private set

    /** One event; a server that leaves out `type` names the event in the SSE `event:` line instead. */
    fun event(event: JsonObject, name: String? = null) {
        when (val type = event.str("type") ?: name) {
            "response.output_item.done" -> event.obj("item")?.let { item ->
                limit.add(item.toString().length)
                items += (event.long("output_index")?.toInt() ?: Int.MAX_VALUE) to item
            }
            "response.output_text.delta" -> event.str("delta")?.let {
                limit.add(it.length)
                deltaText.append(it)
            }
            "response.reasoning_summary_text.delta", "response.reasoning_text.delta" -> event.str("delta")?.let {
                limit.add(it.length)
                val index = if (type == "response.reasoning_summary_text.delta") event.long("summary_index") else event.long("content_index")
                deltaReasoning.getOrPut(Triple(type, event.long("output_index") ?: 0, index ?: 0)) { StringBuilder() }.append(it)
            }
            "response.completed" -> final(event.obj("response") ?: JsonObject(emptyMap()))
            "response.incomplete" -> final(event.obj("response") ?: JsonObject(emptyMap()), incomplete = true)
            "response.failed" -> {
                val error = event.obj("response")?.obj("error")
                throw ProviderException(failure(error?.str("code")))
            }
            "error" -> throw ProviderException(failure(event.str("code") ?: event.obj("error")?.str("code")))
        }
    }

    /**
     * A final reply; an incomplete one keeps its output and usage and stops by its reason (OpenAI's "Models and
     * inference"), and a failed one fails with its error's code, or as Malformed without an error.
     */
    fun final(reply: JsonObject, incomplete: Boolean = reply.str("status") == "incomplete") {
        if (reply.str("status") == "failed") {
            val error = reply.obj("error") ?: throw ProviderException(ProviderError.Malformed)
            throw ProviderException(failure(error.str("code")))
        }
        response = reply
        stop = if (!incomplete) {
            StopReason.END
        } else {
            when (reply.obj("incomplete_details")?.str("reason")) {
                "max_output_tokens" -> StopReason.MAX_TOKENS
                "content_filter" -> StopReason.FILTERED
                else -> StopReason.OTHER
            }
        }
    }

    /** The final reply; a stream that ended without one is Malformed. */
    fun reply(): JsonObject = response ?: throw ProviderException(ProviderError.Malformed)

    /** The reply's output items; a final event without output gives the `output_item.done` items by their `output_index`. */
    fun output(): List<JsonObject> = reply().arr("output").objects().ifEmpty { items.sortedBy { it.first }.map { it.second } }

    /** The tokens that the reply reports, or null (design D6, research r41). */
    fun usage(): Usage? = reply().obj("usage")?.let { usage ->
        val details = usage.obj("input_tokens_details")
        val cached = details?.long("cached_tokens") ?: 0
        val written = details?.long("cache_write_tokens") ?: 0
        Usage(
            input = Wire.minus(usage.long("input_tokens") ?: 0, cached, written),
            output = usage.long("output_tokens") ?: 0,
            cacheRead = cached,
            cacheWrite = written,
            reasoning = usage.obj("output_tokens_details")?.long("reasoning_tokens") ?: 0,
        )
    }

    /** The ChatGPT plan's codes are mapped once, in [ResponsesAdapter]'s catch, which also sees the errors before the stream. */
    private fun failure(code: String?): ProviderError = Wire.streamError(null, code, target)
}
