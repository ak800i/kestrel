package dev.kestrel.app.customization.screen

import dev.kestrel.agent.guidance.DraftStaging
import dev.kestrel.agent.guidance.MemoryChange
import dev.kestrel.agent.guidance.MemorySpot
import dev.kestrel.app.customization.LearnedRoute
import dev.kestrel.app.customization.LearningSwitch
import dev.kestrel.app.customization.RouteLearning
import dev.kestrel.app.customization.SkillDrafter
import dev.kestrel.app.customization.folder.CustomizationsFolder
import dev.kestrel.conversation.ConversationTexts
import dev.kestrel.customization.format.Layout
import dev.kestrel.customization.learning.LearningOperations
import dev.kestrel.customization.learning.LearningView
import dev.kestrel.customization.learning.OutOfDate
import dev.kestrel.customization.learning.PutBack
import dev.kestrel.customization.learning.StoppedRoutine
import dev.kestrel.customization.learning.UnitKind
import dev.kestrel.customization.memory.EntryText
import dev.kestrel.customization.memory.IndexedEntry
import dev.kestrel.customization.memory.MemoryFiles
import dev.kestrel.customization.memory.MemoryWriter
import dev.kestrel.customization.routes.RouteLines
import dev.kestrel.customization.store.CustomizationStore
import dev.kestrel.customization.store.ItemSummary
import dev.kestrel.customization.store.OwnEdit
import dev.kestrel.customization.store.UseRows

/**
 * What the Review tab's learning part may do on the Customizations screen (plan 8H, Task 9): read and change the screen's
 * [state], read the store again ([refresh]), open an item in Kestrel's editor ([openItem]), and say what the owner does
 * with the plain copy that an item left in a chosen folder ([plainCopiesLeft]).
 */
internal interface LearningHost {
    val state: CustomizationsState

    fun update(change: (CustomizationsState) -> CustomizationsState)

    suspend fun refresh()

    suspend fun openItem(id: String)

    fun plainCopiesLeft(path: String, notice: (String) -> String)
}

/** What the Review tab shows of the learning loop (spec 22.3.7 and 22.8): its [view] and whether the switch is on ([suggesting]). */
internal class LearningRead(val view: LearningView, val suggesting: Boolean, val autoRoutes: Boolean, val routes: List<LearnedRoute>) {
    override fun toString(): String = "LearningRead($view, suggesting=$suggesting)"
}

/**
 * The Review tab's learning (spec 22.3.7, 22.8 and 22.8.2; D49; plan 8H, Task 9), which [CustomizationsModel] holds and
 * `CustomizationsActions.of` binds. Each answer goes to the store with what the tab showed, and the screen reads the store
 * again after it:
 * - "May be out of date": Edit opens the unit's editor ([editOutOfDate]: an entry at its spot on the Memory tab, a route
 *   line's or a file's instructions file, a skill's `SKILL.md`); Delete removes it ([deleteOutOfDate]: an entry by the
 *   writer's deletion at its spot, a route line by the owner's revision of its app file without it, a file by the store's
 *   deletion inside the folder's lock, a skill by [SkillsPart.delete]); Keep ([keep]) sets its failed runs to none.
 * - A stopped routine: "Turn on again" ([turnOn]), Edit of its `routine.json` ([editRoutine]; decision 25) and Delete of
 *   its item alone inside the folder's lock ([deleteRoutine]), which leaves a `SKILL.md` beside it.
 * - A removal: "Put back" ([putBack]).
 * - A skill offer's "Draft it" ([draft]) through [drafting], off the main thread, whose draft the tab shows as a group.
 * - The switch "Suggest memories, instructions and skills" ([setSwitch]), read back from its setting after each change.
 * A unit, a line or an item that changed since the tab showed it is left as it is, and the screen says so.
 */
internal class LearningPart(
    private val store: CustomizationStore,
    private val folder: CustomizationsFolder,
    private val switch: LearningSwitch,
    private val drafting: SkillDrafter,
    private val skills: SkillsPart,
    private val host: LearningHost,
) {
    private val operations = LearningOperations(store)
    private val writer = MemoryWriter(store)

    /** What the Review tab shows of the learning loop now. */
    suspend fun read(): LearningRead = LearningRead(operations.view(), switch.on(), switch.routes.mode() == RouteLearning.AUTO, switch.routes.all())

    suspend fun setAutoRoutes(on: Boolean) {
        switch.routes.setMode(if (on) RouteLearning.AUTO else RouteLearning.SUGGEST)
        host.refresh()
    }

    suspend fun forgetRoute(route: LearnedRoute) {
        switch.routes.forget(route)
        host.refresh()
    }

    /** Keep (spec 22.8.2): unit [unit]'s failed runs go back to none. */
    suspend fun keep(unit: String) = answered(operations.keep(unit))

    /** "Turn on again" (spec 22.8.2): routine [item] runs again when its phrasings match. */
    suspend fun turnOn(item: String) = answered(operations.turnOn(item))

    /** "Put back" (spec 22.8.2): the removal [removal] is written again; one that a skill of its name or its line's file refuses now stays removed, and the screen says so. */
    suspend fun putBack(removal: String) {
        val result = operations.putBack(removal)
        if (result == PutBack.Done) folder.changed()
        host.refresh()
        say(
            when (result) {
                PutBack.Done -> null
                PutBack.NameTaken -> CustomizationTexts.NAME_TAKEN
                PutBack.Refused -> CustomizationTexts.CANNOT_PUT_BACK
                PutBack.Gone -> CustomizationTexts.CHANGED
            },
        )
    }

    /** Edit on a unit that may be out of date: its editor, on the tab that lists its item, so that Back returns to that list. */
    suspend fun editOutOfDate(item: OutOfDate) {
        if (item.kind != UnitKind.ENTRY) return edit(item.item, tabOf(item.kind))
        val (spot, entry) = entryAt(item) ?: return changed()
        val key = EntryKey(item.item, spot.base, spot.index)
        host.update { state ->
            val drafts = if (key in state.entryDrafts) state.entryDrafts else state.entryDrafts + (key to EntryText.written(entry.entry))
            state.copy(tab = CustomizationsTab.MEMORY, open = null, entryDrafts = drafts)
        }
    }

    /** Delete on a unit that may be out of date, by its kind's own deletion. */
    suspend fun deleteOutOfDate(out: OutOfDate) {
        when (out.kind) {
            UnitKind.ENTRY -> deleteEntry(out)
            UnitKind.ROUTE_LINE -> deleteRoute(out)
            UnitKind.FILE -> deleteItem(out.item, out.path)
            UnitKind.SKILL -> skills.delete(requireNotNull(Layout.skillOf(out.path)) { "A skill's unit is its SKILL.md" })
        }
    }

    /** Edit on a stopped routine (decision 25): its `routine.json` in Kestrel's editor, over the Skills tab. */
    suspend fun editRoutine(routine: StoppedRoutine) = edit(routine.item, CustomizationsTab.SKILLS)

    /** Delete on a stopped routine: its `routine.json` alone, at the revision that the tab showed; a `SKILL.md` beside it stays. */
    suspend fun deleteRoutine(routine: StoppedRoutine) = deleteItem(routine.item, routine.path)

    /**
     * "Draft it" on a skill offer (spec 22.8.1; plan 8H, "Changes to the design" 15): [drafting] drafts the skill off the main
     * thread, and the Review tab shows its group of pending candidates; a draft that failed leaves the offer and says so.
     */
    suspend fun draft(offer: String) {
        val staged = drafting.draft(offer)
        host.refresh()
        when (staged) {
            is DraftStaging.Staged -> host.update { it.copy(tab = CustomizationsTab.REVIEW, open = null) }
            DraftStaging.Gone -> say(CustomizationTexts.SUGGESTION_GONE)
            null -> say(ConversationTexts.SKILL_NOT_DRAFTED)
        }
    }

    /** The switch "Suggest memories, instructions and skills" (spec 22.8; D49): stored, then read back. */
    suspend fun setSwitch(on: Boolean) {
        switch.set(on)
        val stored = switch.on()
        host.update { it.copy(suggesting = stored) }
    }

    private suspend fun answered(done: Boolean) {
        host.refresh()
        if (!done) say(CustomizationTexts.CHANGED)
    }

    private suspend fun edit(item: String, tab: CustomizationsTab) {
        host.update { it.copy(tab = tab, open = null) }
        host.openItem(item)
    }

    // The entry's deletion at the spot that the tab showed, as the owner's own revision.
    private suspend fun deleteEntry(out: OutOfDate) {
        val (spot) = entryAt(out) ?: return changed()
        val refused = writer.ownChange(MemoryChange.Deleted(spot))
        if (refused == null) folder.changed()
        host.refresh()
        say(refused)
    }

    // The owner's revision of the route line's app file without it, against the revision that the tab showed.
    private suspend fun deleteRoute(out: OutOfDate) {
        val shown = shown(out.item)?.approved ?: return changed()
        val detail = store.itemDetail(out.item)
        val text = detail?.text?.takeIf { detail.approved?.id == shown } ?: return changed()
        val line = UseRows.lineFingerprint(out.text)
        if (RouteLines.lines(text).none { UseRows.lineFingerprint(it) == line }) return changed()
        val result = store.save(OwnEdit(out.item, detail.item.path, RouteLines.without(text) { UseRows.lineFingerprint(it) == line }, shown))
        if (CustomizationTexts.change(result) == null) folder.changed()
        host.refresh()
        say(CustomizationTexts.change(result))
    }

    // Item [item] at the revision that the tab showed, by the store's deletion inside the folder's lock; with a folder
    // chosen, the screen then names the plain copy at [path] that stays there.
    private suspend fun deleteItem(item: String, path: String) {
        val shown = shown(item)?.approved
        val deleted = shown != null && folder.deleting(item) { ignore -> store.delete(item, shown, ignore) }
        host.refresh()
        say(if (deleted) null else CustomizationTexts.CHANGED)
        if (deleted) host.plainCopiesLeft(path, CustomizationTexts::deletePlainCopy)
    }

    // The spot and entry of [out]'s line in its item as the tab showed it; null when that revision no longer holds it.
    private fun entryAt(out: OutOfDate): Pair<MemorySpot, IndexedEntry>? {
        val summary = shown(out.item) ?: return null
        val approved = summary.approved ?: return null
        val line = UseRows.lineFingerprint(out.text)
        val at = summary.read?.let(MemoryFiles::entries)?.firstOrNull { UseRows.lineFingerprint(EntryText.line(it.entry)) == line } ?: return null
        return MemorySpot(summary.path, at.index, approved) to at
    }

    private fun shown(item: String): ItemSummary? = host.state.view?.items?.firstOrNull { it.id == item }

    private suspend fun changed() {
        host.refresh()
        say(CustomizationTexts.CHANGED)
    }

    private fun say(text: String?) = host.update { it.copy(message = text) }

    override fun toString(): String = "LearningPart"

    private companion object {
        // The tab that lists a unit's item: an instructions file's, or a skill's.
        fun tabOf(kind: UnitKind): CustomizationsTab = when (kind) {
            UnitKind.ENTRY -> CustomizationsTab.MEMORY
            UnitKind.ROUTE_LINE, UnitKind.FILE -> CustomizationsTab.INSTRUCTIONS
            UnitKind.SKILL -> CustomizationsTab.SKILLS
        }
    }
}
