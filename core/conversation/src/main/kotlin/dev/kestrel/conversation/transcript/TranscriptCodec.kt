package dev.kestrel.conversation.transcript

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
 * The transcript's stored form (spec 22.2.3; plan 8A): an event's summary as JSON, and its details, the whole event as
 * JSON, compressed with Deflate. The details hold at most [DETAILS_BYTES] of JSON and [COMPRESSED_BYTES] compressed: an
 * event that would pass either has its longest texts shortened to one length, the longest with which both hold, and the
 * characters left out are counted in its summary and its details; one that still passes them with its texts cut to 64
 * characters keeps its summary, and its details hold no event. A reader inflates at most [DETAILS_BYTES], so that no
 * stored row can expand without limit; details that do not decode within that, or that are damaged, are unreadable.
 */
object TranscriptCodec {
    const val DETAILS_BYTES = 256 * 1024
    const val COMPRESSED_BYTES = 64 * 1024
    const val SUMMARY_TEXT = 2_000
    private const val VERSION = 1

    // No text is cut shorter than this: a shorter text is no event's bulk (an id, a kind, a model's name).
    private const val SMALLEST_CUT = 64

    private val json = Json { encodeDefaults = true; ignoreUnknownKeys = true }

    /**
     * An event's stored form, and the summary that [summary] holds as it is in memory ([shown]), which the store gives the
     * screen without reading it back (plan 8B). toString prints only sizes.
     */
    class Encoded(val summary: ByteArray, val details: ByteArray, val shown: TurnSummary) {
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

    fun encode(event: TranscriptEvent): Encoded = encode(event, ::compressed)

    // [compress] is [compressed], which a test wraps to count the encodings that the cut takes.
    internal fun encode(event: TranscriptEvent, compress: (JsonElement?, Int) -> ByteArray?): Encoded {
        val (details, cut) = fitted(json.encodeToJsonElement(TranscriptEvent.serializer(), event), compress)
        val shown = TurnSummary.of(event, cut)
        return Encoded(json.encodeToString(TurnSummary.serializer(), shown).encodeToByteArray(), details, shown)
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

    // The details of [element] within both bounds, and the characters left out: the event whole when it fits; else with every
    // text cut to one length, the longest that fits, which a binary search over the lengths finds in a few encodings
    // whatever the number of texts; else, when even SMALLEST_CUT does not fit, no event, so that it never costs the events
    // of its batch.
    private fun fitted(element: JsonElement, compress: (JsonElement?, Int) -> ByteArray?): Pair<ByteArray, Int> {
        compress(element, 0)?.let { return it to 0 }
        var fits: Pair<ByteArray, Int>? = null
        var low = SMALLEST_CUT
        var high = longest(element) - 1
        while (low <= high) {
            val limit = (low + high) ushr 1
            val (kept, leftOut) = cut(element, limit)
            val details = compress(kept, leftOut)
            if (details == null) {
                high = limit - 1
            } else {
                fits = details to leftOut
                low = limit + 1
            }
        }
        return fits ?: cut(element, SMALLEST_CUT).second.let { leftOut ->
            checkNotNull(compress(null, leftOut)) { "An event's empty details pass their bounds" } to leftOut
        }
    }

    // The details of [element] compressed, or null when they pass either bound; a null [element] is an event too large to keep.
    internal fun compressed(element: JsonElement?, cut: Int): ByteArray? {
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

    // The length of the longest text anywhere in [element]. A type's name is shorter than SMALLEST_CUT, so no cut takes it.
    private fun longest(element: JsonElement): Int = when (element) {
        is JsonObject -> element.values.maxOfOrNull(::longest) ?: 0
        is JsonArray -> element.maxOfOrNull(::longest) ?: 0
        is JsonPrimitive -> if (element.isString) element.content.length else 0
    }

    // [element] with every text cut to [limit] characters, never inside a surrogate pair, in one walk, and the characters
    // that it left out.
    private fun cut(element: JsonElement, limit: Int): Pair<JsonElement, Int> {
        var leftOut = 0
        fun walk(node: JsonElement): JsonElement = when (node) {
            is JsonObject -> JsonObject(node.mapValues { (_, value) -> walk(value) })
            is JsonArray -> JsonArray(node.map(::walk))
            is JsonPrimitive -> if (!node.isString || node.content.length <= limit) {
                node
            } else {
                val text = node.content
                val end = if (Character.isHighSurrogate(text[limit - 1])) limit - 1 else limit
                leftOut += text.length - end
                JsonPrimitive(text.substring(0, end))
            }
        }
        val kept = walk(element)
        return kept to leftOut
    }

    private const val BUFFER = 8 * 1024
}
