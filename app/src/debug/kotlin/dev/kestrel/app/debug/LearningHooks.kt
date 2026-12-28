package dev.kestrel.app.debug

import dev.kestrel.agent.guidance.SuggestionAnswer
import dev.kestrel.agent.guidance.SuggestionKind
import dev.kestrel.agent.guidance.SuggestionOutcome
import dev.kestrel.agent.guidance.SuggestionRef
import dev.kestrel.agent.memory.SkillDrafts
import dev.kestrel.agent.observe.Quoting
import dev.kestrel.agent.port.ModelPort
import dev.kestrel.app.customization.SkillDrafting
import dev.kestrel.app.debug.TestHooks.HookError
import dev.kestrel.customization.learning.LearningOperations
import dev.kestrel.customization.learning.SuggestionDesk
import dev.kestrel.customization.store.ApprovedFile
import dev.kestrel.customization.store.ChangeResult
import dev.kestrel.customization.store.CustomizationRows
import dev.kestrel.customization.store.CustomizationStore
import dev.kestrel.customization.store.ItemLines
import dev.kestrel.customization.store.ItemRead
import dev.kestrel.customization.store.Origin
import dev.kestrel.customization.store.UseRows
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers

/** An open evaluation session's store and its rows, which the learning hooks read (plan 8H, Task 11). */
internal class SessionStorage(val store: CustomizationStore, val rows: CustomizationRows) {
    override fun toString(): String = "SessionStorage"
}

/**
 * `customization-eval`'s hooks of the learning loop (spec 22.8 and 22.9.1; plan 8H, Task 11), each of one evaluation
 * session ([storage]), never of the owner, whose learning state is never a hook's: a call without a session, or of one
 * that is not open, is refused. They answer counts and fixed words only ([CustomizationHookAnswers]):
 * - [state], `do=learning-state`: the session's units and their uses and failures, what is out of date or off, and what
 *   waits;
 * - [accept], `do=suggestion-accept`: the oldest waiting suggestion accepted by the production [SuggestionDesk], except a
 *   skill offer, which [draft] answers;
 * - [draft], `do=skill-draft`: the oldest skill offer answered yes and drafted by the production [SkillDrafting], whose one
 *   model call is the scripted model of a dry script that the series put into Kestrel's scripts ([scripts], by its name),
 *   or without one the profile's own model while a live session is open ([live]), in the app's one flight of each offer's draft ([drafts]);
 * - [approve], `do=draft-approve`: the oldest draft's group approved by the production `CustomizationStore.approveAll`.
 */
internal class LearningHooks(
    private val storage: suspend (session: String) -> SessionStorage?,
    private val drafts: SkillDrafts,
    private val scripts: suspend (name: String) -> String?,
    private val live: suspend () -> ModelPort?,
    private val quoting: suspend () -> Quoting,
    private val nowMillis: () -> Long,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) {
    suspend fun state(session: String?): String {
        val space = open(session)
        val store = space.store
        val files = store.approvedFiles()
        val units = space.rows.read { tables -> Units.of(files, UseRows.snapshot(tables), UseRows.verified(tables)) }
        val learning = LearningOperations(store).view()
        val waiting = SuggestionDesk(store).pending().groupingBy { it.kind }.eachCount()
        val drafted = store.view().pending.filter { it.origin is Origin.Drafted }.mapNotNull { it.importId }.toSet()
        return CustomizationHookAnswers.learningState(
            units,
            outOfDate = learning.outOfDate.size,
            off = learning.stopped.map { it.step },
            suggestions = SuggestionKind.entries.map { waiting[it] ?: 0 },
            drafts = drafted.size,
            removals = learning.removals.size,
        )
    }

    suspend fun accept(session: String?): String {
        val store = open(session).store
        val desk = SuggestionDesk(store)
        val pending = desk.pending()
        val oldest = pending.firstOrNull()
        if (oldest == null || oldest is SuggestionRef.SkillOffer) return CustomizationHookAnswers.suggestionAccepted(oldest?.kind, pending.size, null)
        val before = store.approvedFiles()
        val path = (desk.answer(oldest.id, SuggestionAnswer.ACCEPT) as? SuggestionOutcome.Accepted)?.path
        val after = store.approvedFiles()
        val accepted = after.firstOrNull { it.path == path }?.let { file ->
            val held = before.firstOrNull { it.item == file.item }?.let { lines(oldest, it) }.orEmpty()
            val changed = after.count { made -> before.none { it.item == made.item && it.bytes.contentEquals(made.bytes) } }
            CustomizationHookAnswers.Accepted(lines(oldest, file).count { it !in held }, changed, file.private)
        }
        return CustomizationHookAnswers.suggestionAccepted(oldest.kind, pending.size, accepted)
    }

    suspend fun draft(session: String?, script: String?): String {
        val space = open(session)
        val model = if (script == null) {
            live() ?: throw HookError("add --es $EXTRA_SCRIPT with a dry script, or open a live session, whose profile's model then drafts")
        } else {
            AgentScripts.load(EXTRA_SCRIPT, script, scripts)
        }
        val desk = SuggestionDesk(space.store)
        val offer = desk.pending().firstOrNull { it is SuggestionRef.SkillOffer } ?: return CustomizationHookAnswers.drafted(null)
        val drafting = SkillDrafting(drafts, desk, space.store.skills.routineWrites, { null }, { model }, quoting, nowMillis, io)
        return CustomizationHookAnswers.drafted(drafting.draft(offer.id))
    }

    suspend fun approve(session: String?): String {
        val store = open(session).store
        val drafted = store.view().pending.filter { it.origin is Origin.Drafted }
        val group = drafted.minByOrNull { it.createdMillis }?.importId ?: return CustomizationHookAnswers.draftApproved(emptyList())
        val done = store.approveAll(group, drafted.filter { it.importId == group }.map { it.ref }).filterIsInstance<ChangeResult.Done>().map { it.item }.toSet()
        return CustomizationHookAnswers.draftApproved(store.view().items.filter { it.id in done }.map { it.private })
    }

    private suspend fun open(session: String?): SessionStorage {
        val id = CustomizationHookAnswers.session(session)
        return storage(id) ?: throw HookError("the session $id is not open")
    }

    // The units of a suggestion's kind that [file] holds, by their fingerprints: a route's route lines, a memory entry's entries.
    private fun lines(suggestion: SuggestionRef, file: ApprovedFile): Set<String> {
        val lines = ItemLines.of(file.path, file.bytes)
        return (if (suggestion is SuggestionRef.Route) lines.routes else lines.entries).map(UseRows::lineFingerprint).toSet()
    }

    override fun toString(): String = "LearningHooks"

    /**
     * The units of a session's approved items (plan 8H, "Changes to the design" 2): its route lines ([lines]), its memory
     * entries ([entries]), its instructions files with text of their own ([files]) and its skills ([skills]), each counted
     * with those whose usage rows have uses or failed runs; a unit without a row has neither. toString prints only counts.
     */
    class Units(val verified: Long, val lines: Count, val entries: Count, val files: Count, val skills: Count) {
        override fun toString(): String = "Units(verified=$verified, lines=$lines, entries=$entries, files=$files, skills=$skills)"

        /** How many units of a kind there are, and how many of them were [used] or [failed]. */
        data class Count(val all: Int, val used: Int, val failed: Int) {
            companion object {
                // Each unit's uses and failed runs, or null for a unit without a row.
                fun of(units: List<Pair<Int, Int>?>) = Count(units.size, units.count { (it?.first ?: 0) > 0 }, units.count { (it?.second ?: 0) > 0 })
            }
        }

        companion object {
            /** The units of [files], each item's lines distinct by their fingerprints, with their rows in [rows]. */
            fun of(files: List<ApprovedFile>, rows: UseRows.Snapshot, verified: Long): Units {
                val routes = mutableListOf<Pair<Int, Int>?>()
                val entries = mutableListOf<Pair<Int, Int>?>()
                val texts = mutableListOf<Pair<Int, Int>?>()
                val skills = mutableListOf<Pair<Int, Int>?>()
                for (file in files) {
                    val units = ItemLines.of(file.path, file.bytes)
                    fun line(fingerprint: String) = rows.entry(file.item, fingerprint)?.second?.let { it.uses to it.failedRuns }
                    units.routes.map(UseRows::lineFingerprint).distinct().mapTo(routes, ::line)
                    units.entries.map(UseRows::lineFingerprint).distinct().mapTo(entries, ::line)
                    val own = rows.item(file.item)?.second?.let { it.uses to it.failedRuns }
                    if (units.own) texts += own
                    if (ItemRead.of(file.path, file.bytes) is ItemRead.Skill) skills += own
                }
                return Units(verified, Count.of(routes), Count.of(entries), Count.of(texts), Count.of(skills))
            }
        }
    }
    companion object {
        /** The extra that names skill-draft's dry script. */
        const val EXTRA_SCRIPT = "script"
    }
}
