package dev.kestrel.customization.routes

import dev.kestrel.agent.guidance.RouteDraft
import dev.kestrel.agent.guidance.SuggestionKind
import dev.kestrel.agent.guidance.SuggestionOutcome
import dev.kestrel.agent.guidance.SuggestionRef
import dev.kestrel.agent.memory.RoutePath
import dev.kestrel.customization.format.TextFile
import dev.kestrel.customization.format.TextRead
import dev.kestrel.customization.learning.SuggestionKindRules
import dev.kestrel.customization.learning.WaitingSuggestions
import dev.kestrel.customization.store.Decoded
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
 * The route notes' rules in the ledger of waiting suggestions (spec 22.5.7 and 22.8.1; plan 8E, moved out of
 * `SuggestionDesk` by plan 8H, "Changes to the design" 22). A verified task's admitted route is a first proposal in the
 * usage row `route-proposals` (at most [MAX_PROPOSALS_PER_APP] per app, the oldest going), which no prompt reads; the same
 * route's second proposal is a suggestion in `suggestions`, unless the app's file holds it, it waits already, or the owner
 * rejected it. Accept adds its line under "Routes" as Kestrel's own revision by the store's rule of privacy (a new app
 * file private, an existing one as it is), the line learned with the suggestion's counts (plan 8H); Edit gives the app's
 * file with the line. A route's fingerprint is its app and its key ([RoutePath.key]), as plan 8E stored it.
 */
internal object RouteSuggestions : SuggestionKindRules<RouteDraft, RowCodec.Suggestion> {
    /** At most this many first proposals per app (section 11.9's 20 notes per app). */
    const val MAX_PROPOSALS_PER_APP = 20

    override fun stored(read: Decoded): List<RowCodec.Suggestion> =
        read.tables.usage(UsageIds.SUGGESTIONS)?.payload?.let(RowCodec::suggestions)?.suggestions.orEmpty()

    override fun store(write: StoreWrite, waiting: List<RowCodec.Suggestion>) {
        if (waiting.isEmpty()) {
            write.tables.deleteUsage(UsageIds.SUGGESTIONS)
        } else {
            write.tables.putUsage(UsageRow(UsageIds.SUGGESTIONS, RowCodec.suggestionsPayload(RowCodec.Suggestions(waiting))))
        }
    }

    override fun ref(waiting: RowCodec.Suggestion): SuggestionRef =
        SuggestionRef.Route(waiting.id, waiting.packageName, waiting.appLabel, waiting.path, line(waiting))

    override fun propose(write: StoreWrite, drafts: List<RouteDraft>, waiting: List<RowCodec.Suggestion>, rejected: Set<String>): List<RowCodec.Suggestion> {
        val proposals = proposals(write.read).toMutableList()
        val made = mutableListOf<RowCodec.Suggestion>()
        for (draft in drafts.distinctBy { it.packageName to it.path }) {
            val steps = RoutePath.parse(draft.path) ?: continue
            val path = RoutePath.format(steps)
            val key = RoutePath.key(steps)
            val held = textOf(write.read, RouteLines.path(draft.packageName))?.let { RouteLines.holds(it, path) } == true
            val waits = (waiting + made).any { it.packageName == draft.packageName && RoutePath.key(it.path) == key }
            if (fingerprint(draft.packageName, key) in rejected || held || waits) continue
            val earlier = proposals.indexOfFirst { it.packageName == draft.packageName && RoutePath.key(it.path) == key }
            if (earlier >= 0) {
                val first = proposals.removeAt(earlier)
                made += RowCodec.Suggestion(
                    write.newId(), SuggestionKind.ROUTE.wire, draft.packageName, draft.appLabel, path, draft.version, draft.language, write.read.now,
                    proposals = first.proposals + 1, failedRuns = first.failedRuns,
                )
            } else {
                proposals += RowCodec.RouteProposal(draft.packageName, draft.appLabel, path, draft.version, draft.language, write.read.now)
                val ofApp = proposals.filter { it.packageName == draft.packageName }
                if (ofApp.size > MAX_PROPOSALS_PER_APP) proposals.remove(ofApp.minBy { it.created })
            }
        }
        keepProposals(write, proposals)
        return made
    }

    override fun accept(write: StoreWrite, waiting: RowCodec.Suggestion): SuggestionOutcome {
        val path = RouteLines.path(waiting.packageName)
        val item = write.read.activeAt(path)
        val current = if (item == null) null else textOf(write.read, path) ?: return SuggestionOutcome.Gone
        // The owner may have written the route into the file while it waited: the file holds it, which is what Accept
        // asks, so the suggestion is used up as accepted, and no second line and no learned usage are added.
        if (current != null && RouteLines.holds(current, waiting.path)) return SuggestionOutcome.Accepted(path)
        val line = line(waiting)
        val bytes = RouteLines.withRoute(current, waiting.packageName, line).encodeToByteArray()
        // Plan 8H, decision 4: the accepted line is learned, with the suggestion's counts; the commit makes its one row.
        val seed = LineSeed(Provenance.LEARNED, waiting.proposals, waiting.failedRuns)
        write.commit(item, path, bytes, Origin.Kestrel, privacyOf(item), LineOrigin.ByLine(Provenance.OWNER, mapOf(line to seed)))
        return SuggestionOutcome.Accepted(path)
    }

    override fun edit(write: StoreWrite, waiting: RowCodec.Suggestion): SuggestionEdit {
        val path = RouteLines.path(waiting.packageName)
        val item = write.read.activeAt(path)
        return SuggestionEdit.Route(item?.id, path, item?.approved, privacyOf(item), waiting.packageName, waiting.path, line(waiting), textOf(write.read, path))
    }

    // A route's identity for the rejected ones: its app and its key (RoutePath.key), never a plain id; an Android package
    // always holds a dot, so it never equals another kind's word (plan 8H, decision 22).
    override fun fingerprint(waiting: RowCodec.Suggestion): String = fingerprint(waiting.packageName, RoutePath.key(waiting.path) ?: waiting.path)

    private fun fingerprint(packageName: String, key: String) = WaitingSuggestions.fingerprint("$packageName\n$key")

    // Plan 8E: a new app file that a suggestion makes, by Accept or by the editor after Edit, is private; an existing one
    // keeps its own privacy (the store's one rule).
    private fun privacyOf(item: Item?) = if (item == null) Privacy.PRIVATE else Privacy.INHERIT

    private fun line(suggestion: RowCodec.Suggestion) = RouteLines.line(suggestion.path, suggestion.version, suggestion.language)

    private fun textOf(read: Decoded, path: String): String? =
        read.activeAt(path)?.approved?.let(read::revision)?.let { (TextFile.read(it.content) as? TextRead.Text)?.text }

    private fun proposals(read: Decoded) = read.tables.usage(UsageIds.ROUTE_PROPOSALS)?.payload?.let(RowCodec::proposals)?.proposals.orEmpty()

    private fun keepProposals(write: StoreWrite, proposals: List<RowCodec.RouteProposal>) {
        if (proposals.isEmpty()) {
            write.tables.deleteUsage(UsageIds.ROUTE_PROPOSALS)
        } else {
            write.tables.putUsage(UsageRow(UsageIds.ROUTE_PROPOSALS, RowCodec.proposalsPayload(RowCodec.RouteProposals(proposals))))
        }
    }

    override fun toString(): String = "RouteSuggestions"
}
