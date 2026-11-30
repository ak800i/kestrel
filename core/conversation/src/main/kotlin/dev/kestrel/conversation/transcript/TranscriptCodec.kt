package dev.kestrel.conversation.transcript

import dev.kestrel.agent.EndReason
import dev.kestrel.agent.observe.ScreenText
import dev.kestrel.agent.transcript.CallStatus
import dev.kestrel.agent.transcript.DecisionKind
import dev.kestrel.agent.transcript.EndReasonWords
import dev.kestrel.agent.transcript.RunCause
import dev.kestrel.agent.transcript.RunKind
import dev.kestrel.agent.transcript.TurnEvent
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.io.ByteArrayOutputStream
import java.util.zip.DataFormatException
import java.util.zip.Deflater
import java.util.zip.Inflater

/**
 * What a collapsed row shows of an event (spec 22.2.3; plan 8A): its run's kind and cause, its request, step and model,
 * its call, tool, status and decision, a short text (a result line, a line of the record, a routine's name, a failure's
 * kind or a message's kind), its times, its cost and tokens, how many calls a response held, whether Kestrel hid values
 * in it, a run's end, and how many characters its bound left out of its details. Every text has at most
 * [TranscriptCodec.SUMMARY_TEXT] characters, the "…" of a cut included. toString prints only kinds and counts.
 */
@Serializable
data class TurnSummary(
    val runKind: RunKind? = null,
    val cause: RunCause? = null,
    val request: Int? = null,
    val step: Int? = null,
    val model: String? = null,
    val call: String? = null,
    val tool: String? = null,
    val status: CallStatus? = null,
    val decision: DecisionKind? = null,
    val text: String? = null,
    val millis: Long? = null,
    val credits: Double? = null,
    val inputTokens: Long? = null,
    val outputTokens: Long? = null,
    val calls: Int? = null,
    val hidden: Boolean = false,
    val end: @Serializable(with = EndReasonWords::class) EndReason? = null,
    val cut: Int = 0,
) {
    override fun toString(): String =
        "TurnSummary(runKind=$runKind, cause=$cause, status=$status, decision=$decision, text=${text?.length}, end=$end, cut=$cut)"

    companion object {
        fun of(event: TranscriptEvent, cut: Int): TurnSummary = when (event) {
            is TranscriptEvent.OwnerLine -> TurnSummary(text = short(event.text), cut = cut)
            is TranscriptEvent.KestrelLine -> TurnSummary(text = short(event.text), cut = cut)
            is TranscriptEvent.Run -> when (val run = event.event) {
                is TurnEvent.RunStarted -> TurnSummary(runKind = run.kind, cause = run.cause, model = run.lightweight, text = run.routine?.let(::short), cut = cut)
                is TurnEvent.RunInput -> TurnSummary(cut = cut)
                is TurnEvent.RequestSent -> TurnSummary(request = run.request, step = run.step, model = run.model, cut = cut)
                is TurnEvent.ResponseReceived -> TurnSummary(
                    request = run.request, millis = run.latencyMillis, credits = run.credits, inputTokens = run.usage.input,
                    outputTokens = run.usage.output, calls = run.calls.size, hidden = run.hidden, cut = cut,
                )
                is TurnEvent.RequestFailed -> TurnSummary(request = run.request, text = run.failure.wire, cut = cut)
                is TurnEvent.CallDecided -> TurnSummary(request = run.request, call = run.call, tool = run.tool, decision = run.decision, cut = cut)
                is TurnEvent.ResultSent -> TurnSummary(
                    request = run.request, step = run.step, call = run.call, tool = run.tool, status = run.status,
                    text = run.line?.let(::short), millis = run.actionMillis, cut = cut,
                )
                is TurnEvent.MessageSent -> TurnSummary(step = run.afterStep, text = run.kind.wire, cut = cut)
                is TurnEvent.RunEnded -> TurnSummary(
                    end = run.end, step = run.steps, millis = run.millis, credits = run.credits, inputTokens = run.usage.input,
                    outputTokens = run.usage.output, cut = cut,
                )
            }
        }

        // At most SUMMARY_TEXT characters, the mark of the cut included.
        private fun short(text: String): String = if (text.length <= TranscriptCodec.SUMMARY_TEXT) text else ScreenText.cut(text, TranscriptCodec.SUMMARY_TEXT - 1)
    }
}

/**
 * The transcript's stored form (spec 22.2.3; plan 8A): an event's summary as JSON, and its details, the whole event as
 * JSON, compressed with Deflate. The details hold at most [DETAILS_BYTES] of JSON and [COMPRESSED_BYTES] compressed: an
 * event that would pass either has its longest text halved until both hold, and the characters left out are counted in
 * its summary and its details; one that still passes them when no text of at least 64 characters is left keeps its
 * summary, and its details hold no event. A reader inflates at most [DETAILS_BYTES], so that no stored row can expand without limit;
 * details that do not decode within that, or that are damaged, are unreadable.
 */
object TranscriptCodec {
    const val DETAILS_BYTES = 256 * 1024
    const val COMPRESSED_BYTES = 64 * 1024
    const val SUMMARY_TEXT = 2_000
    private const val VERSION = 1

    // A text shorter than this is no event's bulk (an id, a kind, a model's name), and is never cut.
    private const val SMALLEST_CUT = 64

    private val json = Json { encodeDefaults = true; ignoreUnknownKeys = true }

    /** An event's stored form. toString prints only sizes. */
    class Encoded(val summary: ByteArray, val details: ByteArray) {
        override fun toString(): String = "Encoded(summary=${summary.size} bytes, details=${details.size} bytes)"
    }

    /**
     * An event read back from its details, with the characters that its bound left out ([cut]); [event] is null when the
     * event was too large to keep even after its texts were cut.
     */
    class Decoded(val event: TranscriptEvent?, val cut: Int) {
        override fun toString(): String = "Decoded($event, cut=$cut)"
    }

    @Serializable
    private class StoredDetails(val v: Int, val cut: Int, val event: JsonElement?)

    // An event that still passes a bound when no text of at least SMALLEST_CUT characters is left keeps its summary, and
    // its details hold no event, so that it never costs the events of its batch.
    fun encode(event: TranscriptEvent): Encoded {
        var element: JsonElement? = json.encodeToJsonElement(TranscriptEvent.serializer(), event)
        var cut = 0
        while (true) {
            compressed(element, cut)?.let { details ->
                val summary = json.encodeToString(TurnSummary.serializer(), TurnSummary.of(event, cut)).encodeToByteArray()
                return Encoded(summary, details)
            }
            val whole = checkNotNull(element) { "An event's empty details pass their bounds" }
            val longest = longest(whole)
            if (longest.length < SMALLEST_CUT) {
                element = null
            } else {
                val kept = longest.take(longest.length / 2)
                element = replaced(whole, longest, kept)
                cut += longest.length - kept.length
            }
        }
    }

    /** A summary as stored, or null when it does not decode. */
    fun summary(bytes: ByteArray): TurnSummary? = try {
        json.decodeFromString(TurnSummary.serializer(), bytes.decodeToString())
    } catch (e: SerializationException) {
        null
    } catch (e: IllegalArgumentException) {
        null
    }

    /** The event that [bytes] hold, or null when they pass the bound, are damaged or do not decode. */
    fun details(bytes: ByteArray): Decoded? {
        val inflated = inflated(bytes) ?: return null
        return try {
            val stored = json.decodeFromString(StoredDetails.serializer(), inflated.decodeToString())
            Decoded(stored.event?.let { json.decodeFromJsonElement(TranscriptEvent.serializer(), it) }, stored.cut)
        } catch (e: SerializationException) {
            null
        } catch (e: IllegalArgumentException) {
            null
        }
    }

    // The details of [element] compressed, or null when they pass either bound; a null [element] is an event too large to keep.
    private fun compressed(element: JsonElement?, cut: Int): ByteArray? {
        val plain = json.encodeToString(StoredDetails.serializer(), StoredDetails(VERSION, cut, element)).encodeToByteArray()
        if (plain.size > DETAILS_BYTES) return null
        return deflated(plain).takeIf { it.size <= COMPRESSED_BYTES }
    }

    private fun deflated(bytes: ByteArray): ByteArray {
        val deflater = Deflater(Deflater.BEST_COMPRESSION)
        try {
            deflater.setInput(bytes)
            deflater.finish()
            val out = ByteArrayOutputStream()
            val buffer = ByteArray(BUFFER)
            while (!deflater.finished()) out.write(buffer, 0, deflater.deflate(buffer))
            return out.toByteArray()
        } finally {
            deflater.end()
        }
    }

    // At most DETAILS_BYTES; null when the data is damaged, ends early or would pass the bound.
    private fun inflated(bytes: ByteArray): ByteArray? {
        val inflater = Inflater()
        try {
            inflater.setInput(bytes)
            val out = ByteArrayOutputStream()
            val buffer = ByteArray(BUFFER)
            while (!inflater.finished()) {
                val count = inflater.inflate(buffer)
                if (count == 0 && (inflater.needsInput() || inflater.needsDictionary())) return null
                out.write(buffer, 0, count)
                if (out.size() > DETAILS_BYTES) return null
            }
            return out.toByteArray()
        } catch (e: DataFormatException) {
            return null
        } finally {
            inflater.end()
        }
    }

    // The longest string anywhere in [element], the type's names left out, which are no text of the event.
    private fun longest(element: JsonElement): String = when (element) {
        is JsonObject -> element.filterKeys { it != TYPE }.values.map(::longest).maxByOrNull { it.length }.orEmpty()
        is JsonArray -> element.map(::longest).maxByOrNull { it.length }.orEmpty()
        is JsonPrimitive -> if (element.isString) element.content else ""
    }

    // [element] with the first string that equals [text] replaced by [kept].
    private fun replaced(element: JsonElement, text: String, kept: String): JsonElement {
        var done = false
        fun walk(node: JsonElement): JsonElement = when {
            done -> node
            node is JsonObject -> JsonObject(node.mapValues { (key, value) -> if (key == TYPE) value else walk(value) })
            node is JsonArray -> JsonArray(node.map(::walk))
            node is JsonPrimitive && node.isString && node.content == text -> {
                done = true
                JsonPrimitive(kept)
            }
            else -> node
        }
        return walk(element)
    }

    private const val TYPE = "type"
    private const val BUFFER = 8 * 1024
}
