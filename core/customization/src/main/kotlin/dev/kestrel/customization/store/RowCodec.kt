package dev.kestrel.customization.store

import dev.kestrel.customization.gate.GateResult
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import java.nio.ByteBuffer

/**
 * The payloads of the store's rows (main spec 22.3.2), which `:core:privacy` encrypts as bytes: an item's and a usage
 * row's JSON, and a revision's and a candidate's frame, a version byte, the length of a JSON header, the header and the
 * content's bytes, so that the content stays bytes (a skill's asset from plan 8F, too). Every kind is a fixed word. A
 * payload in a format that this version cannot read is read as none.
 */
internal object RowCodec {
    private const val VERSION: Byte = 1
    private const val HEAD = 5
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    @Serializable
    class ItemPayload(val path: String, val approved: String? = null, val previous: String? = null)

    @Serializable
    private class RevisionHeader(val fingerprint: String, val origin: Origin, val private: Boolean, val base: String? = null, val path: String)

    @Serializable
    private class CandidateHeader(val fingerprint: String, val origin: Origin, val base: String? = null, val path: String, val gate: GateResult)

    /** A usage row's payload: an item's or a path's ignored versions, or the store's count of imports ([UsageIds.IMPORTS]). */
    @Serializable
    class UsagePayload(val ignored: List<String> = emptyList(), val imports: Int = 0, val pins: List<List<String>> = emptyList())

    class RevisionPart(val content: ByteArray, val fingerprint: String, val origin: Origin, val private: Boolean, val base: String?, val path: String)

    class CandidatePart(val bytes: ByteArray, val fingerprint: String, val origin: Origin, val base: String?, val path: String, val gate: GateResult)

    fun itemPayload(payload: ItemPayload): ByteArray = json.encodeToString(ItemPayload.serializer(), payload).encodeToByteArray()

    fun item(bytes: ByteArray): ItemPayload? = decoding { json.decodeFromString(ItemPayload.serializer(), bytes.decodeToString()) }

    fun usagePayload(payload: UsagePayload): ByteArray = json.encodeToString(UsagePayload.serializer(), payload).encodeToByteArray()

    fun usage(bytes: ByteArray): UsagePayload? = decoding { json.decodeFromString(UsagePayload.serializer(), bytes.decodeToString()) }

    fun revisionPayload(content: ByteArray, fingerprint: String, origin: Origin, private: Boolean, base: String?, path: String): ByteArray =
        frame(json.encodeToString(RevisionHeader.serializer(), RevisionHeader(fingerprint, origin, private, base, path)), content)

    fun revision(bytes: ByteArray): RevisionPart? = unframe(bytes)?.let { (header, content) ->
        decoding { json.decodeFromString(RevisionHeader.serializer(), header) }?.let { RevisionPart(content, it.fingerprint, it.origin, it.private, it.base, it.path) }
    }

    fun candidatePayload(bytes: ByteArray, fingerprint: String, origin: Origin, base: String?, path: String, gate: GateResult): ByteArray =
        frame(json.encodeToString(CandidateHeader.serializer(), CandidateHeader(fingerprint, origin, base, path, gate)), bytes)

    fun candidate(bytes: ByteArray): CandidatePart? = unframe(bytes)?.let { (header, content) ->
        decoding { json.decodeFromString(CandidateHeader.serializer(), header) }?.let { CandidatePart(content, it.fingerprint, it.origin, it.base, it.path, it.gate) }
    }

    private fun frame(header: String, content: ByteArray): ByteArray {
        val head = header.encodeToByteArray()
        return ByteBuffer.allocate(HEAD + head.size + content.size).put(VERSION).putInt(head.size).put(head).put(content).array()
    }

    private fun unframe(bytes: ByteArray): Pair<String, ByteArray>? {
        if (bytes.size < HEAD || bytes[0] != VERSION) return null
        val length = ByteBuffer.wrap(bytes, 1, 4).int
        if (length < 0 || length > bytes.size - HEAD) return null
        return bytes.copyOfRange(HEAD, HEAD + length).decodeToString() to bytes.copyOfRange(HEAD + length, bytes.size)
    }

    private inline fun <T> decoding(block: () -> T): T? = try {
        block()
    } catch (e: SerializationException) {
        null
    } catch (e: IllegalArgumentException) {
        null
    }
}
