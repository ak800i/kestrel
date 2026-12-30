package dev.kestrel.customization.store

import dev.kestrel.agent.memory.RoutineStep
import dev.kestrel.customization.gate.GateResult
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerialName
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
    class ItemPayload(val path: String, val approved: String? = null, val previous: String? = null, val folder: ItemFolder? = null, val outside: List<String> = emptyList())

    @Serializable
    private class RevisionHeader(val fingerprint: String, val origin: Origin, val private: Boolean, val base: String? = null, val path: String)

    @Serializable
    private class CandidateHeader(
        val fingerprint: String,
        val origin: Origin,
        val base: String? = null,
        val path: String,
        val gate: GateResult,
        val kind: CandidateKind = CandidateKind.CHANGE,
        val source: String? = null,
        // Its place in the staging of its import or scan (plan 8E); a row of plans 8C and 8D has none and reads as 0.
        val index: Int = 0,
    )

    /**
     * A usage row's payloads, one type for each meaning, none with a default, so that a row of one kind is never read as
     * another: an item's ignored versions (the row of the item's id), the ignored versions of paths that no item has yet
     * ([UsageIds.NEW_PATHS]), the store's count of imports ([UsageIds.IMPORTS]) and the open commands' pins
     * ([UsageIds.PINS]), and, from plan 8E, the routes' first proposals ([UsageIds.ROUTE_PROPOSALS]), the waiting
     * suggestions ([UsageIds.SUGGESTIONS]), the rejected ones ([UsageIds.REJECTED]) and each route line's [EntryUsage], by a
     * random id; from plan 8F, the routines' signature counts ([UsageIds.ROUTINE_SIGNATURES]); from plan 8H, each whole
     * item's [ItemUsage], by a random id, the count of verified tasks ([UsageIds.VERIFIED_TASKS]), the learning loop's
     * removals ([UsageIds.REMOVALS]), the memory suggestions ([UsageIds.MEMORY_SUGGESTIONS]) and the skill offers
     * ([UsageIds.SKILL_OFFERS]).
     */
    @Serializable
    class IgnoredVersions(val fingerprints: List<String>)

    @Serializable
    class NewPathsIgnored(val byPath: Map<String, List<String>>)

    @Serializable
    class ImportCount(val count: Int)

    /** The open commands' pins, each as its revisions' ids, and beside each the command's [own] writes; a row of 1.8.1 has none. */
    @Serializable
    class OpenPins(val pins: List<List<String>>, val own: List<List<OwnWrite>> = emptyList())

    /**
     * A route's first proposal (spec 22.5.7): its app, the path in its one written form, its version and language, its time,
     * and its counts: one proposal for a run's; a converted note's own [proposals] and [failedRuns], 1.1.0's strikes, stored as `strikes` (plan 8E's lossless
     * conversion), which its suggestion and its line's usage keep.
     */
    @Serializable
    class RouteProposal(
        val packageName: String,
        val appLabel: String,
        val path: String,
        val version: String?,
        val language: String?,
        val created: Long,
        val proposals: Int = 1,
        @SerialName("strikes") val failedRuns: Int = 0,
    )

    @Serializable
    class RouteProposals(val proposals: List<RouteProposal>)

    /** A suggestion that waits for the owner (spec 22.8.1): its random id, its kind's fixed word, its route, its time and its counts. */
    @Serializable
    class Suggestion(
        override val id: String,
        val kind: String,
        val packageName: String,
        val appLabel: String,
        val path: String,
        val version: String?,
        val language: String?,
        override val created: Long,
        val proposals: Int = 2,
        @SerialName("strikes") val failedRuns: Int = 0,
    ) : WaitingRow

    @Serializable
    class Suggestions(val suggestions: List<Suggestion>)

    /**
     * A memory entry's suggestion that waits for the owner ([UsageIds.MEMORY_SUGGESTIONS]; spec 22.8.1; plan 8H): its random
     * id, the memory file that Accept adds it to (`owner`), its written line and its time.
     */
    @Serializable
    class MemorySuggestion(override val id: String, val file: String, val line: String, override val created: Long) : WaitingRow

    /** The memory entries' waiting suggestions, by the field word `memory`, which no other payload has. */
    @Serializable
    class MemorySuggestions(val memory: List<MemorySuggestion>)

    /**
     * An offer to save a task kind as a skill that waits for the owner ([UsageIds.SKILL_OFFERS]; spec 22.8.1; plan 8H,
     * "Changes to the design" 15): its random id, the task's [signature], the [conversation] whose model choice its draft
     * uses (null without one), the task's [request] and recorded [steps] that the draft reads, and its time.
     */
    @Serializable
    class SkillOffer(
        override val id: String,
        val signature: String,
        val conversation: String?,
        val request: String,
        val steps: List<RoutineStep>,
        override val created: Long,
    ) : WaitingRow

    /**
     * The skill offers that wait, by the field word `offers`, and the fingerprints of the newest signatures that became
     * skills ([made], oldest first), which no other payload has.
     */
    @Serializable
    class SkillOffers(val offers: List<SkillOffer>, val made: List<String>)

    @Serializable
    class RejectedSuggestions(val rejected: List<String>)

    /** The counts of `FINISHED` runs by a task's signature ([UsageIds.ROUTINE_SIGNATURES]; spec 11.9; plan 8F), by the field word `counts`. */
    @Serializable
    class Signatures(val counts: Map<String, Int>) {
        override fun toString(): String = "Signatures(${counts.size})"
    }

    /**
     * The count of verified tasks ([UsageIds.VERIFIED_TASKS]; spec 22.8.2; plan 8H), by the field word `verified`, never
     * `count`, so that it is never read as an [ImportCount].
     */
    @Serializable
    class VerifiedTasks(val verified: Long)

    /**
     * The learning loop's removals and its marks of due skill folders ([UsageIds.REMOVALS]; spec 22.8.2; plan 8H, Task 5),
     * by the field words `removals` and `dueFolders`, which no other payload has, so that it is never read as another.
     */
    @Serializable
    class RemovalsRow(val removals: List<StoredRemoval>, val dueFolders: List<DueMark>)

    /**
     * One removal: its random [id], its kind's fixed word (`entry`, `route-line`, `skill`), the [item] that it was removed
     * from (a skill's: its SKILL.md's, else a member's), its [path], the removed [line] or the skill folder's [files] and
     * the folder's documents that its deletion recorded as ignored ([ignored], by path), and when it was [removed].
     */
    @Serializable
    class StoredRemoval(
        val id: String,
        val kind: String,
        val item: String,
        val path: String,
        val line: String?,
        val files: List<StoredFile>?,
        val ignored: Map<String, List<String>>?,
        val removed: Long,
    )

    /** A removed skill folder's file: its [path], its [bytes] in Base64 and whether its revision was [private]. */
    @Serializable
    class StoredFile(val path: String, val bytes: String, val private: Boolean)

    /** A skill folder that expiry found due: its [name], and its members with the approved revisions that the mark saw. */
    @Serializable
    class DueMark(val name: String, val shown: Map<String, String?>)

    class RevisionPart(val content: ByteArray, val fingerprint: String, val origin: Origin, val private: Boolean, val base: String?, val path: String)

    class CandidatePart(
        val bytes: ByteArray,
        val fingerprint: String,
        val origin: Origin,
        val base: String?,
        val path: String,
        val gate: GateResult,
        val index: Int,
        val kind: CandidateKind,
        val source: String?,
    )

    fun itemPayload(payload: ItemPayload): ByteArray = json.encodeToString(ItemPayload.serializer(), payload).encodeToByteArray()

    fun item(bytes: ByteArray): ItemPayload? = decoding { json.decodeFromString(ItemPayload.serializer(), bytes.decodeToString()) }

    fun ignoredPayload(payload: IgnoredVersions): ByteArray = encode(IgnoredVersions.serializer(), payload)

    fun ignored(bytes: ByteArray): IgnoredVersions? = decode(IgnoredVersions.serializer(), bytes)

    fun newPathsPayload(payload: NewPathsIgnored): ByteArray = encode(NewPathsIgnored.serializer(), payload)

    fun newPaths(bytes: ByteArray): NewPathsIgnored? = decode(NewPathsIgnored.serializer(), bytes)

    fun importsPayload(payload: ImportCount): ByteArray = encode(ImportCount.serializer(), payload)

    fun imports(bytes: ByteArray): ImportCount? = decode(ImportCount.serializer(), bytes)

    fun pinsPayload(payload: OpenPins): ByteArray = encode(OpenPins.serializer(), payload)

    fun pins(bytes: ByteArray): OpenPins? = decode(OpenPins.serializer(), bytes)

    fun proposalsPayload(payload: RouteProposals): ByteArray = encode(RouteProposals.serializer(), payload)

    fun proposals(bytes: ByteArray): RouteProposals? = decode(RouteProposals.serializer(), bytes)

    fun suggestionsPayload(payload: Suggestions): ByteArray = encode(Suggestions.serializer(), payload)

    fun suggestions(bytes: ByteArray): Suggestions? = decode(Suggestions.serializer(), bytes)

    fun memorySuggestionsPayload(payload: MemorySuggestions): ByteArray = encode(MemorySuggestions.serializer(), payload)

    fun memorySuggestions(bytes: ByteArray): MemorySuggestions? = decode(MemorySuggestions.serializer(), bytes)

    fun skillOffersPayload(payload: SkillOffers): ByteArray = encode(SkillOffers.serializer(), payload)

    fun skillOffers(bytes: ByteArray): SkillOffers? = decode(SkillOffers.serializer(), bytes)

    fun rejectedPayload(payload: RejectedSuggestions): ByteArray = encode(RejectedSuggestions.serializer(), payload)

    fun rejected(bytes: ByteArray): RejectedSuggestions? = decode(RejectedSuggestions.serializer(), bytes)

    fun signaturesPayload(payload: Signatures): ByteArray = encode(Signatures.serializer(), payload)

    fun signatures(bytes: ByteArray): Signatures? = decode(Signatures.serializer(), bytes)

    fun entryPayload(payload: EntryUsage): ByteArray = encode(EntryUsage.serializer(), payload)

    fun entry(bytes: ByteArray): EntryUsage? = decode(EntryUsage.serializer(), bytes)

    fun itemUsagePayload(payload: ItemUsage): ByteArray = encode(ItemUsage.serializer(), payload)

    fun itemUsage(bytes: ByteArray): ItemUsage? = decode(ItemUsage.serializer(), bytes)

    fun verifiedPayload(payload: VerifiedTasks): ByteArray = encode(VerifiedTasks.serializer(), payload)

    fun verified(bytes: ByteArray): VerifiedTasks? = decode(VerifiedTasks.serializer(), bytes)

    fun removalsPayload(payload: RemovalsRow): ByteArray = encode(RemovalsRow.serializer(), payload)

    fun removals(bytes: ByteArray): RemovalsRow? = decode(RemovalsRow.serializer(), bytes)

    fun revisionPayload(content: ByteArray, fingerprint: String, origin: Origin, private: Boolean, base: String?, path: String): ByteArray =
        frame(json.encodeToString(RevisionHeader.serializer(), RevisionHeader(fingerprint, origin, private, base, path)), content)

    fun revision(bytes: ByteArray): RevisionPart? = unframe(bytes)?.let { (header, content) ->
        decoding { json.decodeFromString(RevisionHeader.serializer(), header) }?.let { RevisionPart(content, it.fingerprint, it.origin, it.private, it.base, it.path) }
    }

    fun candidatePayload(
        bytes: ByteArray,
        fingerprint: String,
        origin: Origin,
        base: String?,
        path: String,
        gate: GateResult,
        index: Int,
        kind: CandidateKind = CandidateKind.CHANGE,
        source: String? = null,
    ): ByteArray = frame(json.encodeToString(CandidateHeader.serializer(), CandidateHeader(fingerprint, origin, base, path, gate, kind, source, index)), bytes)

    fun candidate(bytes: ByteArray): CandidatePart? = unframe(bytes)?.let { (header, content) ->
        decoding { json.decodeFromString(CandidateHeader.serializer(), header) }
            ?.let { CandidatePart(content, it.fingerprint, it.origin, it.base, it.path, it.gate, it.index, it.kind, it.source) }
    }

    private fun <T> encode(serializer: KSerializer<T>, value: T): ByteArray = json.encodeToString(serializer, value).encodeToByteArray()

    private fun <T> decode(serializer: KSerializer<T>, bytes: ByteArray): T? = decoding { json.decodeFromString(serializer, bytes.decodeToString()) }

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

/** A waiting suggestion's row of any kind (spec 22.8.1; plan 8H, "Changes to the design" 22): its random [id] and when it was [created]. */
internal interface WaitingRow {
    val id: String
    val created: Long
}
