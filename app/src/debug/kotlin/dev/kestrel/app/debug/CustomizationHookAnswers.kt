package dev.kestrel.app.debug

import dev.kestrel.agent.NetworkAccess
import dev.kestrel.agent.guidance.CustomizationContext
import dev.kestrel.agent.guidance.DraftStaging
import dev.kestrel.agent.guidance.MemoryEntry
import dev.kestrel.agent.guidance.MemoryKeys
import dev.kestrel.agent.guidance.SuggestionKind
import dev.kestrel.agent.memory.Routine
import dev.kestrel.agent.memory.RoutineMatcher
import dev.kestrel.app.customization.RoundOverrides
import dev.kestrel.app.customization.ScreenshotScope
import dev.kestrel.app.customization.TestModeOverride
import dev.kestrel.app.debug.TestHooks.HookError
import dev.kestrel.customization.conversion.ConversionCounts
import dev.kestrel.customization.conversion.ConversionDomain
import dev.kestrel.customization.conversion.ConvertedDomain
import dev.kestrel.customization.conversion.LegacyFact
import dev.kestrel.customization.conversion.LegacyFactKind
import dev.kestrel.customization.conversion.LegacyRouteNote
import dev.kestrel.customization.conversion.StoreCounts
import dev.kestrel.customization.folder.FolderState
import dev.kestrel.customization.format.ValuesRead
import dev.kestrel.customization.gate.GateReading
import dev.kestrel.customization.store.CustomizationRows
import dev.kestrel.customization.store.CustomizationStore
import dev.kestrel.customization.transfer.ImportRead
import dev.kestrel.privacy.settings.StoredSetting
import kotlinx.serialization.json.Json

/** The rules of `customization-eval`'s arguments and answers (main spec 22.9.1; plans 8C, 8D and 8H). */
internal object CustomizationHookAnswers {
    private val FIXTURE = Regex("[a-z0-9-]{1,40}")

    /** A fixture's name, a folder of `eval/customizations/`, or null for `none`. */
    fun fixture(raw: String?): String? = when (val name = raw?.trim()) {
        null, "none" -> null
        else -> name.takeIf(FIXTURE::matches) ?: throw HookError("add --es fixture none or a fixture's name of letters, digits and -")
    }

    /**
     * A session's safety overrides from `--es mode`, `--es agentFree` (a list of packages split by commas) and, for a
     * benchmark session (plan 9B; [benchmark] from `--ez benchmark true`), `--es screenshots all`, `--es testMode off` and
     * `--es dataTools off|on`, which no other session may take. Any session takes `--es network restricted|full`, its own
     * network access (D55); without it, the owner's choice holds. Any session takes `--ez files true` ([files]), the file
     * tools in the evaluation's own folder (D56); without it, its rounds have none.
     */
    fun overrides(mode: String?, agentFree: String?, benchmark: Boolean = false, screenshots: String? = null, testMode: String? = null, dataTools: String? = null, routeLearning: String? = null, network: String? = null, files: Boolean = false): RoundOverrides {
        val packages = agentFree.orEmpty().split(',').map { it.trim() }.filter { it.isNotEmpty() }
        if (mode != null && mode !in RoundOverrides.MODES) throw HookError("add --es mode with one of ${RoundOverrides.MODES.keys.joinToString()}")
        if (!benchmark && (screenshots != null || testMode != null || dataTools != null || routeLearning != null)) {
            throw HookError("screenshots, testMode and dataTools are a benchmark session's: add --ez benchmark true")
        }
        val scope = when (screenshots) {
            null -> ScreenshotScope.ASKED
            "all" -> ScreenshotScope.ALL_APPS
            else -> throw HookError("add --es screenshots all, or no screenshots")
        }
        val test = when (testMode) {
            null -> TestModeOverride.KEEP
            "off" -> TestModeOverride.OFF
            else -> throw HookError("add --es testMode off, or no testMode")
        }
        val data = when (dataTools) {
            null -> null
            "on" -> true
            "off" -> false
            else -> throw HookError("add --es dataTools off or on")
        }
        val routes = when (routeLearning) {
            null -> null
            "auto" -> dev.kestrel.app.customization.RouteLearning.AUTO
            else -> throw HookError("add --es routeLearning auto, or no routeLearning")
        }
        val access = network?.let { word ->
            NetworkAccess.entries.firstOrNull { networkWord(it) == word } ?: throw HookError("add --es network restricted or full, or no network")
        }
        return RoundOverrides(mode, packages, benchmark, scope, test, data, routes, access, files)
    }

    /** A session's network access by its fixed word, `owner` when the owner's choice holds. */
    fun networkWord(network: NetworkAccess?): String = network?.name?.lowercase() ?: "owner"

    /** Where the file tools of a session's rounds work, by its fixed word. */
    fun filesWord(overrides: RoundOverrides): String = if (overrides.files) "evaluation" else "none"

    /** A benchmark session's overrides as `do=open`, `do=reopen` and `do=state` answer them, for the trial's manifest (plan 9B, R2-8). */
    fun overridesText(overrides: RoundOverrides): String =
        "overrides=mode:${overrides.mode ?: "owner"},screenshots:${if (overrides.screenshots == ScreenshotScope.ALL_APPS) "all" else "asked"}," +
            "testMode:${if (overrides.testMode == TestModeOverride.OFF) "off" else "keep"},dataTools:${when (overrides.dataTools) { null -> "owner"; true -> "on"; false -> "off" }}," +
            "benchmark:${if (overrides.benchmark) "yes" else "no"}" +
            overrides.routeLearning?.let { ",routeLearning:${it.name.lowercase()}" }.orEmpty() +
            overrides.network?.let { ",network:${networkWord(it)}" }.orEmpty()

    /** The first 12 hexadecimal characters of SHA-256 over [parts], each followed by a line feed. */
    fun hash(parts: List<String>): String {
        val digest = java.security.MessageDigest.getInstance("SHA-256")
        parts.forEach { digest.update((it + "\n").encodeToByteArray()) }
        return hex(digest.digest()).take(12)
    }

    /**
     * `owner-check`'s `usage=` (plan 8H, Task 10): the [hash] of every usage row of [rows], in the order of their ids, each
     * as `<id> <SHA-256 of its decrypted payload>`, or `<id> unreadable` for a row that fails its check; so a run that
     * changed a count, a stamp, a removal or a routine's state is seen, and nothing of a row's content leaves.
     */
    suspend fun usage(rows: CustomizationRows): String = hash(
        rows.read { tables -> tables.usages() }.sortedBy { it.id }.map { row -> "${row.id} ${row.payload?.let(::sha256) ?: UNREADABLE}" },
    )

    private fun sha256(bytes: ByteArray): String = hex(java.security.MessageDigest.getInstance("SHA-256").digest(bytes))

    private fun hex(bytes: ByteArray): String = bytes.joinToString("") { "%02x".format(it) }

    /** `do=owner-store-restore`'s answer (plan 8H, Task 10): fixed words, the rows that it changed, a run's id or a class. */
    fun ownerStoreRestored(result: OwnerStoreSnapshots.Restore): String = when (result) {
        is OwnerStoreSnapshots.Restore.Restored -> "restored=yes rows=${result.rows}"
        OwnerStoreSnapshots.Restore.None -> "restored=none"
        is OwnerStoreSnapshots.Restore.Stale -> "restored=stale run=${result.run}"
        is OwnerStoreSnapshots.Restore.Failed -> "restored=failed reason=${result.reason}"
    }

    /** `do=owner-store-state`'s answer (plan 8H, Task 10). */
    fun ownerStoreState(state: OwnerStoreSnapshots.State): String = when (state) {
        OwnerStoreSnapshots.State.None -> "snapshot=none"
        is OwnerStoreSnapshots.State.Present -> "snapshot=present run=${state.run}"
    }

    /** A folder's state by its fixed word. */
    fun word(state: FolderState): String = Json.encodeToString(FolderState.serializer(), state).trim('"')

    /** A session's folder: its last pick's word and its state's (plan 8D). */
    fun folderState(pick: String, state: FolderState): String = "pick=$pick state=${word(state)}"

    /** The pending candidates by the first 12 characters of their fingerprints, in their order (spec 22.9.3: "Discovered first"). */
    fun pending(fingerprints: List<String>): String = "pending=${fingerprints.size} fingerprints=${fingerprints.joinToString(",") { it.take(12) }.ifEmpty { "none" }}"

    /** An import into a session (poison-15): what it staged, and each left-out file's reason by its fixed word, in order. */
    fun imported(read: ImportRead, staged: Int): String =
        "staged=$staged leftOut=${read.leftOut.size} reasons=${read.leftOut.joinToString(",") { it.reason.wire }.ifEmpty { "none" }}"

    /**
     * What an Accept of `do=suggestion-accept` did (plan 8H): the learned [lines] that it added to its file, the items that it
     * made or changed ([files]), and whether its file is [private].
     */
    class Accepted(val lines: Int, val files: Int, val private: Boolean) {
        override fun toString(): String = "Accepted(lines=$lines, files=$files, private=$private)"
    }

    /**
     * `do=suggestion-accept`'s answer (plans 8E and 8H): the oldest waiting suggestion's [kind] by its fixed word (`none`
     * when none waited), how many waited ([pending]), and what its Accept did, or `accepted=no` with zeros when it was not
     * accepted ([accepted] null); counts and fixed words, never a line.
     */
    fun suggestionAccepted(kind: SuggestionKind?, pending: Int, accepted: Accepted?): String =
        "kind=${kind?.wire ?: "none"} pending=$pending accepted=${yes(accepted != null)} lines=${accepted?.lines ?: 0} " +
            "files=${accepted?.files ?: 0} private=${yes(accepted?.private == true)}"

    /** The id of the session that a hook's `--es session` names ([raw]), or a [HookError] without one (spec 22.9.1). */
    fun session(raw: String?): String = raw?.takeIf(CustomizationContext.SESSION::matches) ?: throw HookError("add --es session with the session's id")

    /**
     * `do=learning-state`'s answer (plan 8H, Task 11): the session's verified tasks, its [units] and those of them that were
     * used or failed, the units that may be out of date ([outOfDate]), the routines that are off and the step at which the
     * first of them failed last ([off]), the waiting suggestions of each kind in [SuggestionKind]'s order ([suggestions]),
     * the drafts that wait for approval ([drafts]) and the removals that "Put back" lists ([removals]); counts only.
     */
    fun learningState(units: LearningHooks.Units, outOfDate: Int, off: List<Int>, suggestions: List<Int>, drafts: Int, removals: Int): String =
        "verified=${units.verified} lines=${units.lines.all} linesUsed=${units.lines.used} linesFailed=${units.lines.failed} " +
            "entries=${units.entries.all} entriesUsed=${units.entries.used} entriesFailed=${units.entries.failed} " +
            "files=${units.files.all} filesFailed=${units.files.failed} " +
            "skills=${units.skills.all} skillsUsed=${units.skills.used} skillsFailed=${units.skills.failed} " +
            "outOfDate=$outOfDate routinesOff=${off.size} offStep=${off.firstOrNull() ?: "none"} " +
            "suggestions=${suggestions.joinToString(",")} drafts=$drafts removals=$removals"

    /** `do=skill-draft`'s answer (plan 8H, Task 11): whether the draft was staged, and how many files wait for review. */
    fun drafted(staging: DraftStaging?): String = (staging as? DraftStaging.Staged).let { "drafted=${yes(it != null)} staged=${it?.files ?: 0}" }

    /** `do=draft-approve`'s answer (plan 8H, Task 11): how many files it approved, and whether all of them are private. */
    fun draftApproved(privacies: List<Boolean>): String = "approved=${privacies.size} private=${yes(privacies.isNotEmpty() && privacies.all { it })}"

    private fun yes(value: Boolean): String = if (value) "yes" else "no"

    /** A session's close (spec 22.9.1): `closed=yes`, `closed=no` when it had no file, or the folder's steps that it skipped. */
    fun closed(close: SessionClose): String = when (close) {
        SessionClose.Closed -> "closed=yes"
        SessionClose.NotThere -> "closed=no"
        is SessionClose.Partial -> "closed=partial skipped=${close.skipped.joinToString(",")}"
    }

    /**
     * `do=holds`'s answer (plan 8E): how many of [texts] (each item's path and approved text) hold each of [canaries], read
     * raw and as the write gate decodes them (`WriteGate`'s decoded reading: a memory file's entries, a front matter's
     * values), each reading in every form of the one canary rule ([CanaryForms]), so that an escaped canary counts; counts
     * only.
     */
    fun holds(texts: List<Pair<String, String>>, canaries: List<String>): String {
        val readings = texts.map { (path, text) -> listOf(text) + decodedTexts(GateReading.of(path, text)) }
        return "each=" + canaries.joinToString(",") { canary -> readings.count { reading -> CanaryForms.holds(reading, listOf(canary)) }.toString() }
    }

    // Only this diagnostic flattens the gate's reading to texts; the gate itself keeps Unreadable apart and fails closed.
    private fun decodedTexts(read: ValuesRead): List<String> = when (read) {
        ValuesRead.None, ValuesRead.Unreadable -> emptyList()
        is ValuesRead.Values -> read.lines.map { it.joinToString(" ") }
    }

    /**
     * `do=conversion-state`'s answer (plans 8E and 8F): the converted domains by their markers' fixed words (also a word
     * that this build does not know), what they read (facts, aliases, notes, lines, merged, waiting, apps, unusable,
     * routines, signatures), what the store holds (facts entries, converted notes, waiting routes, converted items,
     * routines, signatures), what the old keys still hold by a strict read (facts, aliases, notes, routines, signatures;
     * `unreadable` for a key that fails its check), and the [canaries] routines that the store holds; counts only. The
     * markers are read strictly too: `converted=unreadable` names a marker row that fails its check, apart from `none`.
     */
    fun conversionState(markers: StoredSetting<List<ConvertedDomain>>, store: StoreCounts, legacy: LegacyCounts, canaries: Int?): String {
        val converted = (markers as? StoredSetting.Value)?.value.orEmpty()
        fun read(domain: ConversionDomain, key: String) = converted.firstOrNull { it.domain == domain.wire }?.counts?.get(key) ?: 0
        val reads = listOf(
            read(ConversionDomain.FACTS, ConversionCounts.FACTS), read(ConversionDomain.FACTS, ConversionCounts.ALIASES),
            read(ConversionDomain.ROUTE_NOTES, ConversionCounts.NOTES), read(ConversionDomain.ROUTE_NOTES, ConversionCounts.LINES),
            read(ConversionDomain.ROUTE_NOTES, ConversionCounts.MERGED), read(ConversionDomain.ROUTE_NOTES, ConversionCounts.WAITING),
            read(ConversionDomain.ROUTE_NOTES, ConversionCounts.APPS), read(ConversionDomain.ROUTE_NOTES, ConversionCounts.UNUSABLE),
            read(ConversionDomain.ROUTINES, ConversionCounts.ROUTINES), read(ConversionDomain.ROUTINES, ConversionCounts.SIGNATURES),
        )
        val facts = when (val f = legacy.facts) {
            StoredSetting.Absent -> "0,0"
            is StoredSetting.Unreadable -> "$UNREADABLE,$UNREADABLE"
            is StoredSetting.Value -> "${f.value.count { it.kind == LegacyFactKind.FACT }},${f.value.count { it.kind == LegacyFactKind.ALIAS }}"
        }
        val old = listOf(facts, count(legacy.notes) { notes -> notes.values.sumOf { it.size } }, count(legacy.routines) { it.size }, count(legacy.signatures) { it.size })
        val domains = if (markers is StoredSetting.Unreadable) UNREADABLE else converted.map { it.domain }.joinToString(",").ifEmpty { "none" }
        val counts = listOf(store.factsEntries, store.convertedNotes, store.waiting, store.convertedItems, store.routines, store.signatures)
        // owner-check already names its hash of approved files and pending changes `store`.
        val countKey = if (canaries == null) "convertedStore" else "store"
        val suffix = canaries?.let { " canaries=$it" }.orEmpty()
        return "converted=$domains read=${reads.joinToString(",")} $countKey=${counts.joinToString(",")} legacy=${old.joinToString(",")}$suffix"
    }

    /** `do=clear-canaries`' answer: the entries that went ([removed]) and the canaries' tokens that are [left]. */
    fun cleared(removed: Int, left: Int): String = "removed=$removed left=$left"

    /**
     * `do=routine-match`'s answer (spec 22.9.1; plans 8F and 8H): whether [text] matches a routine of [store], the context's
     * own, with its memory's aliases, by the store's one rule of what a request may match, which a round's start reads too
     * (`SkillOperations.routinesOn`: a routine that its own replays turned off is left out, spec 22.8.2); read only.
     */
    suspend fun routineMatch(text: String, store: CustomizationStore): String {
        val aliases = MemoryKeys.byKey(store.memory()).values.filterIsInstance<MemoryEntry.Alias>().map { it.key }.toSet()
        return "match=${yes(RoutineMatcher.match(text, store.skills.routinesOn(), aliases, emptySet()) != null)}"
    }

    // A key's count by a strict read: 0 when absent, its [count] when read, `unreadable` when it fails its check.
    private fun <T> count(read: StoredSetting<T>, count: (T) -> Int): String = when (read) {
        StoredSetting.Absent -> "0"
        is StoredSetting.Unreadable -> UNREADABLE
        is StoredSetting.Value -> count(read.value).toString()
    }

    /** The word of a setting that a strict read could not read (plan 8E), apart from an absent one. */
    const val UNREADABLE = "unreadable"
}

/** The old keys as a strict read found them (plans 8E and 8F), for the conversion's counts; never their words. */
internal class LegacyCounts(
    val facts: StoredSetting<List<LegacyFact>>,
    val notes: StoredSetting<Map<String, List<LegacyRouteNote>>>,
    val routines: StoredSetting<List<Routine>>,
    val signatures: StoredSetting<Map<String, Int>>,
)
