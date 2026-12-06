package dev.kestrel.customization.routes

import dev.kestrel.agent.guidance.Learning
import dev.kestrel.agent.guidance.RouteDraft
import dev.kestrel.agent.guidance.SuggestionAnswer
import dev.kestrel.agent.guidance.SuggestionKind
import dev.kestrel.agent.guidance.SuggestionOutcome
import dev.kestrel.agent.guidance.SuggestionRef
import dev.kestrel.agent.memory.RoutePath
import dev.kestrel.customization.format.TextFile
import dev.kestrel.customization.format.TextRead
import dev.kestrel.customization.store.CustomizationStore
import dev.kestrel.customization.store.Decoded
import dev.kestrel.customization.store.Fingerprint
import dev.kestrel.customization.store.Item
import dev.kestrel.customization.store.LineOrigin
import dev.kestrel.customization.store.LineSeed
import dev.kestrel.customization.store.Origin
import dev.kestrel.customization.store.Privacy
import dev.kestrel.customization.store.Provenance
import dev.kestrel.customization.store.RowCodec
import dev.kestrel.customization.store.StoreWrite
import dev.kestrel.customization.store.UsageIds
import dev.kestrel.customization.store.UsageRow

/**
 * What "Edit" on a suggestion gives Kestrel's editor (spec 22.8.1): the app's file at [path] ([item] at its approved
 * revision [base], or a new file), with the line, unsaved, as [text]; [privacy] is the one that its Accept would give
 * (Task 12's review I2 of plan 8E): a new app file of the owner's route notes is private, an existing one keeps its own.
 * toString prints lengths.
 */
class SuggestionEdit internal constructor(
    val item: String?,
    val path: String,
    val base: String?,
    val privacy: Privacy,
    private val packageName: String,
    private val route: String,
    private val line: String,
    approved: String?,
) {
    /** The file's approved text with the line, or a new app file with it. */
    val text: String = onto(approved)

    /**
     * [draft], the owner's unsaved text of the same file, with the line added under "Routes" (Task 12's review M1): never
     * in place of what he typed; a draft that holds the route already stays as it is.
     */
    fun onto(draft: String?): String = if (draft != null && RouteLines.holds(draft, route)) draft else RouteLines.withRoute(draft, packageName, line)

    override fun toString(): String = "SuggestionEdit(new=${item == null}, privacy=$privacy, text=${text.length})"
}

/** What "Edit" on a suggestion did (spec 22.8.1): [Taken] for the editor, [Waits] when the editor cannot take it now, or [Gone]. */
sealed interface SuggestionEditing {
    class Taken(val edit: SuggestionEdit) : SuggestionEditing {
        override fun toString(): String = "Taken($edit)"
    }

    /** The caller's editor could not take [edit] without replacing unsaved text, so the suggestion still waits. */
    class Waits(val edit: SuggestionEdit) : SuggestionEditing {
        override fun toString(): String = "Waits($edit)"
    }

    data object Gone : SuggestionEditing
}

/**
 * The route notes' part of the learning loop in the owner's store (spec 22.5.7 and 22.8.1; plan 8E). A verified task's
 * admitted route is a first proposal in the usage row `route-proposals` (at most [MAX_PROPOSALS_PER_APP] per app, the
 * oldest going), which no prompt reads; the same route's second proposal is a suggestion in `suggestions`, unless the
 * app's file holds it, it waits already, or the owner rejected it (`rejected-suggestions`). Accept adds its line under
 * "Routes" as Kestrel's own revision by the store's rule of privacy (a new app file private, an existing one as it is),
 * the line learned with the suggestion's counts (plan 8H); Reject keeps its fingerprint; Edit takes it for the editor. A suggestion goes after
 * [LIFETIME_MILLIS] without an answer. Each call is one transaction of [store].
 */
class SuggestionDesk(private val store: CustomizationStore) : Learning {
    override suspend fun proposeRoutes(drafts: List<RouteDraft>): List<SuggestionRef> {
        // No route, no transaction: the usage rows stay as they are.
        if (drafts.isEmpty()) return emptyList()
        return proposing(drafts)
    }

    private suspend fun proposing(drafts: List<RouteDraft>): List<SuggestionRef> = store.writing { write ->
        val proposals = proposals(write.read).toMutableList()
        val suggestions = live(write.read).toMutableList()
        val rejected = rejected(write.read)
        val made = mutableListOf<SuggestionRef>()
        for (draft in drafts.distinctBy { it.packageName to it.path }) {
            val steps = RoutePath.parse(draft.path) ?: continue
            val path = RoutePath.format(steps)
            val key = RoutePath.key(steps)
            val known = fingerprint(draft.packageName, key)
            val held = textOf(write.read, RouteLines.path(draft.packageName))?.let { RouteLines.holds(it, path) } == true
            if (known in rejected || held || suggestions.any { it.packageName == draft.packageName && RoutePath.key(it.path) == key }) continue
            val earlier = proposals.indexOfFirst { it.packageName == draft.packageName && RoutePath.key(it.path) == key }
            if (earlier >= 0) {
                val first = proposals.removeAt(earlier)
                val suggestion = RowCodec.Suggestion(
                    write.newId(), SuggestionKind.ROUTE.wire, draft.packageName, draft.appLabel, path, draft.version, draft.language, write.read.now,
                    proposals = first.proposals + 1, failedRuns = first.failedRuns,
                )
                suggestions += suggestion
                made += ref(suggestion)
            } else {
                proposals += RowCodec.RouteProposal(draft.packageName, draft.appLabel, path, draft.version, draft.language, write.read.now)
                val ofApp = proposals.filter { it.packageName == draft.packageName }
                if (ofApp.size > MAX_PROPOSALS_PER_APP) proposals.remove(ofApp.minBy { it.created })
            }
        }
        keepProposals(write, proposals)
        keepSuggestions(write, suggestions)
        made
    }

    override suspend fun answer(id: String, answer: SuggestionAnswer): SuggestionOutcome = store.writing { write ->
        val suggestions = live(write.read).toMutableList()
        val suggestion = suggestions.firstOrNull { it.id == id } ?: return@writing SuggestionOutcome.Gone.also { keepSuggestions(write, suggestions) }
        suggestions.remove(suggestion)
        keepSuggestions(write, suggestions)
        when (answer) {
            SuggestionAnswer.REJECT -> {
                val rejected = rejected(write.read) + fingerprint(suggestion.packageName, RoutePath.key(suggestion.path) ?: suggestion.path)
                write.tables.putUsage(UsageRow(UsageIds.REJECTED, RowCodec.rejectedPayload(RowCodec.RejectedSuggestions(rejected.sorted()))))
                SuggestionOutcome.Rejected
            }
            SuggestionAnswer.ACCEPT -> accepted(write, suggestion)
        }
    }

    /** The suggestions that wait now, oldest first, for the Review tab. */
    suspend fun pending(): List<SuggestionRef> = store.reading { read ->
        live(read).sortedBy { it.created }.map(::ref)
    }

    /**
     * "Edit" (spec 22.8.1): suggestion [id] as the app's file with its line, for Kestrel's editor, taken only when [takes]
     * accepts it (Task 12's review M1: an editor that holds unsaved text of another new file cannot take it, and then the
     * suggestion still waits); one transaction, so that the file that [takes] judged is the file that it gets, and a
     * caller that writes its draft in [takes] writes it in the same step as its judgment (plan 8E's final fix round).
     */
    suspend fun edit(id: String, takes: (SuggestionEdit) -> Boolean = { true }): SuggestionEditing = store.writing { write ->
        val suggestions = live(write.read).toMutableList()
        val suggestion = suggestions.firstOrNull { it.id == id } ?: return@writing SuggestionEditing.Gone
        val path = RouteLines.path(suggestion.packageName)
        val item = write.read.activeAt(path)
        val edit = SuggestionEdit(item?.id, path, item?.approved, privacyOf(item), suggestion.packageName, suggestion.path, line(suggestion), textOf(write.read, path))
        if (!takes(edit)) return@writing SuggestionEditing.Waits(edit)
        suggestions.remove(suggestion)
        keepSuggestions(write, suggestions)
        SuggestionEditing.Taken(edit)
    }

    private fun accepted(write: StoreWrite, suggestion: RowCodec.Suggestion): SuggestionOutcome {
        val path = RouteLines.path(suggestion.packageName)
        val item = write.read.activeAt(path)
        val current = if (item == null) null else textOf(write.read, path) ?: return SuggestionOutcome.Gone
        // The owner may have written the route into the file while it waited: the file holds it, which is what Accept
        // asks, so the suggestion is used up as accepted, and no second line and no learned usage are added.
        if (current != null && RouteLines.holds(current, suggestion.path)) return SuggestionOutcome.Accepted(path)
        val line = line(suggestion)
        val bytes = RouteLines.withRoute(current, suggestion.packageName, line).encodeToByteArray()
        // Plan 8H, decision 4: the accepted line is learned, with the suggestion's counts; the commit makes its one row.
        val seed = LineSeed(Provenance.LEARNED, suggestion.proposals, suggestion.failedRuns)
        write.commit(item, path, bytes, Origin.Kestrel, privacyOf(item), LineOrigin.ByLine(Provenance.OWNER, mapOf(line to seed)))
        return SuggestionOutcome.Accepted(path)
    }

    // Plan 8E: a new app file that a suggestion makes, by Accept or by the editor after Edit, is private; an existing one
    // keeps its own privacy (the store's one rule).
    private fun privacyOf(item: Item?) = if (item == null) Privacy.PRIVATE else Privacy.INHERIT

    private fun line(suggestion: RowCodec.Suggestion) = RouteLines.line(suggestion.path, suggestion.version, suggestion.language)

    private fun ref(suggestion: RowCodec.Suggestion) = SuggestionRef(
        suggestion.id, SuggestionKind.of(suggestion.kind) ?: SuggestionKind.ROUTE, suggestion.packageName, suggestion.appLabel, suggestion.path, line(suggestion),
    )

    // A route's identity for the rejected ones: its app and its key (RoutePath.key), never a plain id.
    private fun fingerprint(packageName: String, key: String) = Fingerprint.of("$packageName\n$key".encodeToByteArray())

    private fun textOf(read: Decoded, path: String): String? =
        read.activeAt(path)?.approved?.let(read::revision)?.let { (TextFile.read(it.content) as? TextRead.Text)?.text }

    private fun proposals(read: Decoded) = read.tables.usage(UsageIds.ROUTE_PROPOSALS)?.payload?.let(RowCodec::proposals)?.proposals.orEmpty()

    private fun suggestions(read: Decoded) = read.tables.usage(UsageIds.SUGGESTIONS)?.payload?.let(RowCodec::suggestions)?.suggestions.orEmpty()

    private fun rejected(read: Decoded) = read.tables.usage(UsageIds.REJECTED)?.payload?.let(RowCodec::rejected)?.rejected.orEmpty().toSet()

    // The suggestions that have not passed their 7 days at this transaction's time.
    private fun live(read: Decoded) = suggestions(read).filter { it.created + LIFETIME_MILLIS >= read.now }

    private fun keepProposals(write: StoreWrite, proposals: List<RowCodec.RouteProposal>) {
        if (proposals.isEmpty()) {
            write.tables.deleteUsage(UsageIds.ROUTE_PROPOSALS)
        } else {
            write.tables.putUsage(UsageRow(UsageIds.ROUTE_PROPOSALS, RowCodec.proposalsPayload(RowCodec.RouteProposals(proposals))))
        }
    }

    private fun keepSuggestions(write: StoreWrite, suggestions: List<RowCodec.Suggestion>) {
        if (suggestions.isEmpty()) {
            write.tables.deleteUsage(UsageIds.SUGGESTIONS)
        } else {
            write.tables.putUsage(UsageRow(UsageIds.SUGGESTIONS, RowCodec.suggestionsPayload(RowCodec.Suggestions(suggestions))))
        }
    }

    override fun toString(): String = "SuggestionDesk"

    companion object {
        /** A suggestion waits 7 days (spec 22.8.1). */
        const val LIFETIME_MILLIS = 7L * 24 * 60 * 60 * 1000

        /** At most this many first proposals per app (section 11.9's 20 notes per app). */
        const val MAX_PROPOSALS_PER_APP = 20
    }
}
