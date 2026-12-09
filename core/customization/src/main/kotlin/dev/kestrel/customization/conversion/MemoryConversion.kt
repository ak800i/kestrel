package dev.kestrel.customization.conversion

import dev.kestrel.agent.memory.RoutePath
import dev.kestrel.agent.memory.Routine
import dev.kestrel.customization.format.InstructionsFormat
import dev.kestrel.customization.format.InstructionsRead
import dev.kestrel.customization.format.Layout
import dev.kestrel.customization.format.RoutineFormat
import dev.kestrel.customization.format.SkillNames
import dev.kestrel.customization.format.TextFile
import dev.kestrel.customization.format.TextRead
import dev.kestrel.customization.gate.WriteGate
import dev.kestrel.customization.memory.FactWord
import dev.kestrel.customization.memory.FactsFormat
import dev.kestrel.customization.memory.StoredFact
import dev.kestrel.customization.routes.RouteLines
import dev.kestrel.customization.store.ConvertedNote
import dev.kestrel.customization.store.CustomizationRows
import dev.kestrel.customization.store.CustomizationTables
import dev.kestrel.customization.store.Decoded
import dev.kestrel.customization.store.Ids
import dev.kestrel.customization.store.Item
import dev.kestrel.customization.store.LineOrigin
import dev.kestrel.customization.store.LineSeed
import dev.kestrel.customization.store.Origin
import dev.kestrel.customization.store.Privacy
import dev.kestrel.customization.store.Provenance
import dev.kestrel.customization.store.RowCodec
import dev.kestrel.customization.store.StoreWrite
import dev.kestrel.customization.store.UsageIds
import dev.kestrel.customization.store.UsageReadOnce
import dev.kestrel.customization.store.UsageRow
import dev.kestrel.screen.model.Signature
import kotlin.coroutines.cancellation.CancellationException

/**
 * The conversion of 1.1.0's memory in one context (spec 22.5.6; D45; plans 8E and 8F), one transaction per domain, each with its
 * marker, so that a crash leaves the old state or the new one and a second run does nothing, also after "Delete all
 * customizations", whose deletion takes the old keys with it and marks each domain ([deleteOld]).
 * It reads strictly and loses nothing: a domain whose
 * key or markers cannot be read is left as it is, and reported; every fact and every note is kept whole.
 *
 * - **Facts and aliases** become one private structured `facts` item at [Layout.CONVERTED_FACTS], every fact as it was,
 *   with no limit on their number or length.
 * - **Route notes**: the active notes (two verified proposals) of each route that is a path of the fixed verbs become one
 *   line under "Routes" of `instructions/apps/<package>.instructions.md`, a new one or the owner's, whose revision of the
 *   conversion is private; a route that the owner's file holds joins his line. The line's usage keeps every note whole
 *   and their sums as its proposals and failed runs. Every other note waits as a first proposal with its counts, and so do
 *   the routes of an app whose file Kestrel cannot use, so that no note that 1.1.0 kept out of every prompt enters one.
 * - **Routines** (plan 8F): each routine becomes a private `skills/<slug>/routine.json` in `RoutineFormat`'s form, whole,
 *   also one that `RoutineFormat.read` refuses or one larger than a folder's limit; its slug is unique among the active
 *   items' skill folders and the routines before it. The signature counts are added into the store's usage row.
 */
class MemoryConversion(
    rows: CustomizationRows,
    private val clock: () -> Long,
    private val newId: () -> String = Ids::random,
    private val gate: WriteGate = WriteGate(),
) {
    // Each transaction reads the usage rows at most once (plan cln-99).
    private val rows: CustomizationRows = UsageReadOnce.of(rows)

    /**
     * Converts the facts, the route notes and the routines (plan 8F), each when it is not converted yet and its old state
     * can be read, and answers each domain's outcome: a domain whose transaction fails is [DomainOutcome.Failed] and changed
     * nothing, and the next domain still runs.
     */
    suspend fun run(): ConversionReport = ConversionReport(ConversionDomain.entries.map { convert(it) })

    /**
     * Converts [domain] in one transaction of its own, with its marker: [DomainOutcome.Earlier] when the markers name it,
     * [DomainOutcome.Unreadable] when they or one of its old keys cannot be read, which changes nothing, and
     * [DomainOutcome.Failed] when the transaction fails, which changes nothing either.
     */
    suspend fun convert(domain: ConversionDomain): DomainOutcome = try {
        rows.converting { tables, legacy ->
            val markers = markers(legacy) ?: return@converting DomainOutcome.Unreadable(domain)
            if (markers.any { it.domain == domain.wire }) return@converting DomainOutcome.Earlier(domain)
            when (domain) {
                ConversionDomain.FACTS -> facts(tables, legacy)
                ConversionDomain.ROUTE_NOTES -> routeNotes(tables, legacy)
                ConversionDomain.ROUTINES -> routines(tables, legacy)
            }
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        DomainOutcome.Failed(domain, e)
    }

    /**
     * Marks every domain converted in a context that this build makes new, which holds no old memory (review M2 of Task
     * 10): an evaluation session's. Its markers are a conversion's of nothing, and no old key is read.
     */
    suspend fun markNew() {
        rows.converting { _, legacy -> ConversionDomain.entries.forEach { legacy.markConverted(nothing(it)) } }
    }

    private fun facts(tables: CustomizationTables, legacy: LegacyMemory): DomainOutcome {
        val facts = when (val read = legacy.facts()) {
            LegacyRead.Unreadable -> return DomainOutcome.Unreadable(ConversionDomain.FACTS)
            LegacyRead.Absent -> emptyList()
            is LegacyRead.Value -> read.value
        }
        if (facts.isNotEmpty()) {
            val write = StoreWrite(Decoded(tables, clock()), newId, gate)
            val stored = facts.map { StoredFact(it.key, it.value, if (it.kind == LegacyFactKind.ALIAS) FactWord.ALIAS else FactWord.FACT, it.created) }
            // Plan 8H: 1.1.0's facts and aliases are the owner's own.
            write.commit(null, free(write), FactsFormat.write(stored), Origin.Conversion(ConversionDomain.FACTS.wire), Privacy.PRIVATE, LineOrigin.OWNER)
        }
        legacy.deleteFacts()
        return converted(
            legacy,
            ConversionDomain.FACTS,
            ConversionCounts.FACTS to facts.count { it.kind == LegacyFactKind.FACT },
            ConversionCounts.ALIASES to facts.count { it.kind == LegacyFactKind.ALIAS },
        )
    }

    private fun routeNotes(tables: CustomizationTables, legacy: LegacyMemory): DomainOutcome {
        val byApp = when (val read = legacy.routeNotes()) {
            LegacyRead.Unreadable -> return DomainOutcome.Unreadable(ConversionDomain.ROUTE_NOTES)
            LegacyRead.Absent -> emptyMap()
            is LegacyRead.Value -> read.value
        }
        val write = StoreWrite(Decoded(tables, clock()), newId, gate)
        val waiting = mutableListOf<RowCodec.RouteProposal>()
        var notes = 0
        var lines = 0
        var merged = 0
        var apps = 0
        var unusable = 0
        for ((packageName, stored) in byApp.toSortedMap()) {
            notes += stored.size
            val ordered = stored.sortedBy { it.created }
            val routes = ordered.map { note -> RoutePath.parse(note.path)?.let(RoutePath::format) }
            val active = ordered.indices.filter { ordered[it].proposals >= 2 && routes[it] != null }
            ordered.indices.filter { it !in active }.forEach { waiting += proposal(packageName, routes[it] ?: ordered[it].path, ordered[it]) }
            if (active.isEmpty()) continue
            // Notes of one route are one line, by the route's identity (RoutePath.key): 1.1.0 stored a row's element label,
            // and the line is written in the newest note's form.
            val groups = active.groupBy({ RoutePath.key(routes[it]!!)!! }, { ordered[it] }).values.associateBy { group ->
                RoutePath.parse(group.maxBy { it.created }.path)!!.let(RoutePath::format)
            }
            val path = RouteLines.path(packageName)
            val item = write.read.activeAt(path)
            val text = item?.let { usableText(write, it) }
            if (item != null && text == null) {
                // An owner's file that Kestrel cannot use takes no line: its routes wait whole, and the file stays as it is.
                unusable++
                groups.forEach { (route, group) -> group.forEach { waiting += proposal(packageName, route, it) } }
                continue
            }
            var next = text
            // Plan 8H, decision 4: each line takes its notes whole as its seed, an added line learned and a joined line the
            // owner's (or the row that it has already), so that the commit gives every line one row.
            val seeds = mutableMapOf<String, LineSeed>()
            for ((route, group) in groups) {
                val existing = next?.let { RouteLines.lineOf(it, route) }
                if (existing != null) {
                    seeds[existing] = seed(Provenance.OWNER, group)
                    merged++
                    continue
                }
                val newest = group.maxBy { it.created }
                val line = RouteLines.line(route, newest.version, newest.language)
                next = RouteLines.withRoute(next, packageName, line)
                seeds[line] = seed(Provenance.LEARNED, group)
                lines++
            }
            // Spec 22.5.6: the file holds the owner's memory now, so it is private, also when every route joined a line of his.
            val origin = Origin.Conversion(ConversionDomain.ROUTE_NOTES.wire)
            write.commit(item, path, requireNotNull(next).encodeToByteArray(), origin, Privacy.PRIVATE, LineOrigin.ByLine(Provenance.OWNER, seeds))
            apps++
        }
        if (waiting.isNotEmpty()) {
            val earlier = tables.usage(UsageIds.ROUTE_PROPOSALS)?.payload?.let(RowCodec::proposals)?.proposals.orEmpty()
            tables.putUsage(UsageRow(UsageIds.ROUTE_PROPOSALS, RowCodec.proposalsPayload(RowCodec.RouteProposals(earlier + waiting))))
        }
        legacy.deleteRouteNotes()
        return converted(
            legacy,
            ConversionDomain.ROUTE_NOTES,
            ConversionCounts.NOTES to notes,
            ConversionCounts.LINES to lines,
            ConversionCounts.MERGED to merged,
            ConversionCounts.WAITING to waiting.size,
            ConversionCounts.APPS to apps,
            ConversionCounts.UNUSABLE to unusable,
        )
    }

    // Spec 22.5.6 (plan 8F): every routine whole, in its stored order, as a private routine.json of a skill folder of its
    // own, and the signature counts added into the store's; both keys are read before anything is written.
    private fun routines(tables: CustomizationTables, legacy: LegacyMemory): DomainOutcome {
        val routines = when (val read = legacy.routines()) {
            LegacyRead.Unreadable -> return DomainOutcome.Unreadable(ConversionDomain.ROUTINES)
            LegacyRead.Absent -> emptyList()
            is LegacyRead.Value -> read.value
        }
        val signatures = when (val read = legacy.signatures()) {
            LegacyRead.Unreadable -> return DomainOutcome.Unreadable(ConversionDomain.ROUTINES)
            LegacyRead.Absent -> emptyMap()
            is LegacyRead.Value -> read.value
        }
        val write = StoreWrite(Decoded(tables, clock()), newId, gate)
        val taken = write.read.active().mapNotNull { Layout.skillOf(it.path) }.toMutableSet()
        val origin = Origin.Conversion(ConversionDomain.ROUTINES.wire)
        for (routine in routines) {
            val slug = SkillNames.slug(routine.name, taken)
            taken += slug
            // Plan 8H: 1.1.0's routines were saved by the owner's "save that as", so they are his.
            write.commit(null, Layout.routinePath(slug), RoutineFormat.write(recordedScreens(routine)), origin, Privacy.PRIVATE, LineOrigin.OWNER)
        }
        if (signatures.isNotEmpty()) {
            val earlier = tables.usage(UsageIds.ROUTINE_SIGNATURES)?.payload?.let(RowCodec::signatures)?.counts.orEmpty()
            val counts = earlier + signatures.mapValues { (signature, count) -> (earlier[signature] ?: 0) + count }
            tables.putUsage(UsageRow(UsageIds.ROUTINE_SIGNATURES, RowCodec.signaturesPayload(RowCodec.Signatures(counts))))
        }
        legacy.deleteRoutines()
        return converted(legacy, ConversionDomain.ROUTINES, ConversionCounts.ROUTINES to routines.size, ConversionCounts.SIGNATURES to signatures.size)
    }

    // Spec 22.5.6 and 9.2: 1.1.0's snapshots could give Android's window list between two screens, after a tap that opened
    // an activity, as a screen without an app, and its routines recorded that as a step's screen before or after it. Such a
    // signature records no screen that a replay could find again, so the converted step keeps none; the agent's tools reach
    // no screen without an app. Every other field of the routine converts as it was.
    private fun recordedScreens(routine: Routine): Routine = routine.copy(
        steps = routine.steps.map { step -> step.copy(before = step.before?.takeIf(::showsApp), after = step.after?.takeIf(::showsApp)) },
    )

    private fun showsApp(signature: Signature): Boolean = signature.packageName != null

    // The text of the owner's app file when Kestrel can use it: text, and an instructions file that it reads.
    private fun usableText(write: StoreWrite, item: Item): String? {
        val revision = write.approvedOf(item) ?: return null
        if (InstructionsFormat.read(item.path, revision.content) !is InstructionsRead.Used) return null
        return (TextFile.read(revision.content) as? TextRead.Text)?.text
    }

    // A note that waits as a first proposal, whole: its route (or its text, when it is no route), counts, version and language.
    private fun proposal(packageName: String, path: String, note: LegacyRouteNote) =
        RowCodec.RouteProposal(packageName, packageName, path, note.version, note.language, note.created, note.proposals, note.strikes)

    // The seed of a line that takes the [group]'s notes whole, with their sums as its proposals and failed runs, which join
    // the row that the line has already (a line that a suggestion added) or make one of [provenance].
    private fun seed(provenance: Provenance, group: List<LegacyRouteNote>) = LineSeed(
        provenance,
        group.sumOf { it.proposals },
        group.sumOf { it.strikes },
        group.map { ConvertedNote(it.version, it.language, it.proposals, it.strikes, it.created) },
    )

    // The conversion's facts item's path, or the first of converted-2.facts, converted-3.facts, … that no active item has.
    private fun free(write: StoreWrite): String {
        if (write.read.activeAt(Layout.CONVERTED_FACTS) == null) return Layout.CONVERTED_FACTS
        val stem = Layout.CONVERTED_FACTS.removeSuffix(Layout.FACTS_SUFFIX)
        return generateSequence(2) { it + 1 }.map { "$stem-$it${Layout.FACTS_SUFFIX}" }.first { write.read.activeAt(it) == null }
    }

    override fun toString(): String = "MemoryConversion"

    companion object {
        /**
         * The owner's deletion of all of a context's memory (Task 13's review of plan 8E; plan 8F): inside the transaction of
         * a "Delete all customizations", the old memory's keys go, the routines' two among them,
         * also a key that cannot be read (deleting needs no read), and each domain that no conversion marked yet is marked
         * as a conversion of nothing, so that no later conversion brings back what the owner deleted. A domain marked
         * earlier keeps its marker and counts, and so does a marker of a domain that this build does not know; markers
         * that cannot be read stay as they are, strictly, and convert nothing anyway.
         */
        fun deleteOld(legacy: LegacyMemory) {
            legacy.deleteFacts()
            legacy.deleteRouteNotes()
            legacy.deleteRoutines()
            val markers = markers(legacy) ?: return
            ConversionDomain.entries.filter { domain -> markers.none { it.domain == domain.wire } }.forEach { legacy.markConverted(nothing(it)) }
        }

        // A domain's marker with what it read, set in the domain's transaction: the one form of a conversion's outcome.
        private fun converted(legacy: LegacyMemory, domain: ConversionDomain, vararg counts: Pair<String, Int>): DomainOutcome.Converted =
            DomainOutcome.Converted(domain, counts.toMap()).also { legacy.markConverted(it.converted) }

        // Each domain's marker of a conversion of nothing, by its counts' words: a new context's (markNew) and a deleted old
        // memory's (deleteOld).
        private fun nothing(domain: ConversionDomain): ConvertedDomain {
            val words = when (domain) {
                ConversionDomain.FACTS -> listOf(ConversionCounts.FACTS, ConversionCounts.ALIASES)
                ConversionDomain.ROUTE_NOTES -> listOf(
                    ConversionCounts.NOTES, ConversionCounts.LINES, ConversionCounts.MERGED,
                    ConversionCounts.WAITING, ConversionCounts.APPS, ConversionCounts.UNUSABLE,
                )
                ConversionDomain.ROUTINES -> listOf(ConversionCounts.ROUTINES, ConversionCounts.SIGNATURES)
            }
            return ConvertedDomain(domain.wire, words.associateWith { 0 })
        }

        // The markers, or null when they cannot be read: then no domain can tell whether it was converted, and none converts.
        private fun markers(legacy: LegacyMemory): List<ConvertedDomain>? = when (val read = legacy.converted()) {
            LegacyRead.Unreadable -> null
            LegacyRead.Absent -> emptyList()
            is LegacyRead.Value -> read.value
        }
    }
}
