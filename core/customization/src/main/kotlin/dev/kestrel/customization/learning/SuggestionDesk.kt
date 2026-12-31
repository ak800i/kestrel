package dev.kestrel.customization.learning

import dev.kestrel.agent.guidance.DraftStaging
import dev.kestrel.agent.guidance.Learning
import dev.kestrel.agent.guidance.RouteDraft
import dev.kestrel.agent.guidance.SuggestionAnswer
import dev.kestrel.agent.guidance.SuggestionOutcome
import dev.kestrel.agent.guidance.SuggestionRef
import dev.kestrel.agent.memory.MemoryDraft
import dev.kestrel.agent.memory.Recording
import dev.kestrel.agent.memory.SkillDraft
import dev.kestrel.customization.memory.EntryText
import dev.kestrel.customization.memory.MemoryFormat
import dev.kestrel.customization.memory.MemoryWriter
import dev.kestrel.customization.routes.RouteLines
import dev.kestrel.customization.store.CustomizationStore
import dev.kestrel.customization.store.Privacy
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/**
 * What "Edit" on a suggestion gives Kestrel's editor (spec 22.8.1), by its kind: the file at [path] ([item] at its
 * approved revision [base], or a new file) with the suggestion's line, unsaved, as [text]; [privacy] is the one that its
 * Accept would give (Task 12's review I2 of plan 8E): a new file that a suggestion makes is private, an existing one keeps
 * its own. toString prints lengths.
 */
sealed interface SuggestionEdit {
    val item: String?
    val path: String
    val base: String?
    val privacy: Privacy

    /** The file's approved text with the line, or a new file with it. */
    val text: String

    /**
     * [draft], the owner's unsaved text of the same file, with the line added (Task 12's review M1): never in place of what
     * he typed; a draft that holds the line already stays as it is.
     */
    fun onto(draft: String?): String

    /** A route line (plan 8E), which goes under "Routes" of the app's file. */
    class Route internal constructor(
        override val item: String?,
        override val path: String,
        override val base: String?,
        override val privacy: Privacy,
        private val packageName: String,
        private val route: String,
        private val line: String,
        approved: String?,
    ) : SuggestionEdit {
        override val text: String = onto(approved)

        override fun onto(draft: String?): String = if (draft != null && RouteLines.holds(draft, route)) draft else RouteLines.withRoute(draft, packageName, line)

        override fun toString(): String = "Route(new=${item == null}, privacy=$privacy, text=${text.length})"
    }

    /** A memory entry (plan 8H): its written [line], a new entry of the memory file at [path] (`memory/owner.md`). */
    class Memory internal constructor(
        override val item: String?,
        override val path: String,
        override val base: String?,
        override val privacy: Privacy,
        val line: String,
        approved: String?,
    ) : SuggestionEdit {
        override val text: String = onto(approved)

        override fun onto(draft: String?): String =
            if (draft != null && MemoryFormat.entryLines(draft).any { it.entry != null && EntryText.written(it.entry) == line }) draft else MemoryFormat.added(draft, EntryText.lineOf(line))

        override fun toString(): String = "Memory(new=${item == null}, privacy=$privacy, line=${line.length})"
    }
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
 * The learning loop's suggestions in the owner's store (spec 22.5.7 and 22.8.1; plans 8E and 8H): the one [Learning] over
 * the one ledger of waiting suggestions ([WaitingSuggestions], "Changes to the design" 22 of plan 8H), whose kinds are
 * the route lines ([RouteSuggestions]), the memory entries ([MemorySuggestions]) and the skill offers ([SkillOffers]). A
 * suggestion waits [WaitingSuggestions.LIFETIME_MILLIS] without an answer; Accept writes it as Kestrel's own revision, or
 * for a skill offer wants its draft, which [stageDraft] stages for review; Reject keeps its fingerprint; Edit takes it for
 * the editor. Each call is one transaction of [store].
 */
class SuggestionDesk(private val store: CustomizationStore) : Learning {
    private val memory = MemorySuggestions(MemoryWriter(store))
    private val ledger = WaitingSuggestions(listOf(RouteSuggestions, memory, SkillOffers))

    override suspend fun proposeRoutes(drafts: List<RouteDraft>): List<SuggestionRef> {
        // No route, no transaction: the usage rows stay as they are.
        if (drafts.isEmpty()) return emptyList()
        return store.writing { write -> ledger.propose(write, RouteSuggestions, drafts) }
    }

    override suspend fun proposeMemory(drafts: List<MemoryDraft>): List<SuggestionRef> {
        if (drafts.isEmpty()) return emptyList()
        return store.writing { write -> ledger.propose(write, memory, drafts) }
    }

    override suspend fun offerSkill(signature: String, recording: Recording, conversation: String?): SuggestionRef? =
        store.writing { write -> ledger.propose(write, SkillOffers, listOf(SkillOfferDraft(signature, recording, conversation))).singleOrNull() }

    override suspend fun stageDraft(offer: String, draft: SkillDraft): DraftStaging {
        val caller = currentCoroutineContext()
        return store.writing { write ->
            // The transaction does not suspend. Throw inside it to roll back both files and the offer together.
            DraftedSkills.stage(write, draft, offer).also { caller.ensureActive() }
        }
    }

    override suspend fun answer(id: String, answer: SuggestionAnswer): SuggestionOutcome = store.writing { write -> ledger.answer(write, id, answer) }

    /** The suggestions that wait now, of every kind, oldest first, for the Review tab and the transcript's cards. */
    suspend fun pending(): List<SuggestionRef> = store.reading { read -> ledger.pending(read) }

    /**
     * "Edit" (spec 22.8.1): suggestion [id] as its file with its line, for Kestrel's editor, taken only when [takes]
     * accepts it (Task 12's review M1: an editor that holds unsaved text of another new file cannot take it, and then the
     * suggestion still waits); one transaction, so that the file that [takes] judged is the file that it gets, and a
     * caller that writes its draft in [takes] writes it in the same step as its judgment (plan 8E's final fix round).
     */
    suspend fun edit(id: String, takes: (SuggestionEdit) -> Boolean = { true }): SuggestionEditing = store.writing { write -> ledger.edit(write, id, takes) }

    override fun toString(): String = "SuggestionDesk"
}
