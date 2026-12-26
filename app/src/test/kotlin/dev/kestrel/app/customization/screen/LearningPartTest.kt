package dev.kestrel.app.customization.screen

import dev.kestrel.agent.guidance.CustomizationContext
import dev.kestrel.agent.guidance.DraftStaging
import dev.kestrel.agent.memory.MemoryDraft
import dev.kestrel.agent.memory.Recording
import dev.kestrel.agent.memory.Routine
import dev.kestrel.agent.memory.RoutineStep
import dev.kestrel.agent.memory.SkillDraft
import dev.kestrel.agent.tools.Tools
import dev.kestrel.app.agent.MemorySettings
import dev.kestrel.app.conversation.ComposerHandoff
import dev.kestrel.app.customization.LearningSwitch
import dev.kestrel.app.customization.SkillDrafter
import dev.kestrel.app.customization.folder.CustomizationsFolder
import dev.kestrel.app.customization.transfer.ShareCache
import dev.kestrel.conversation.ConversationTexts
import dev.kestrel.customization.folder.Choice
import dev.kestrel.customization.folder.FolderStatus
import dev.kestrel.customization.folder.GrantCheck
import dev.kestrel.customization.folder.PickResult
import dev.kestrel.customization.format.RoutineFormat
import dev.kestrel.customization.guidance.StoreGuidance
import dev.kestrel.customization.learning.LearningScope
import dev.kestrel.customization.learning.SuggestionDesk
import dev.kestrel.customization.learning.UnitKind
import dev.kestrel.customization.routes.RouteLines
import dev.kestrel.customization.store.ChangeResult
import dev.kestrel.customization.store.CustomizationStore
import dev.kestrel.customization.store.ItemLines
import dev.kestrel.customization.store.OwnEdit
import dev.kestrel.customization.store.UsageIds
import dev.kestrel.customization.store.UsageRow
import dev.kestrel.customization.store.UseRows
import dev.kestrel.customization.testing.MemoryRows
import dev.kestrel.customization.testing.testStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.util.Base64

/**
 * The Review tab's learning (spec 22.3.7, 22.8 and 22.8.2; plan 8H, Task 9, behaviours 2 to 4), on a store in memory whose
 * usage rows are written in their stored shapes, as the learning loop's recording leaves them.
 */
class LearningPartTest {
    @get:Rule
    val temporary = TemporaryFolder()

    // A context's folder that records each deletion's items.
    private class RecordingFolder : CustomizationsFolder {
        val deletions = mutableListOf<Set<String>>()

        override suspend fun status(): FolderStatus = FolderStatus.NONE

        override suspend fun deletingItems(items: Set<String>, delete: suspend (Map<String, Set<String>>) -> Boolean): Boolean {
            deletions += items
            return delete(items.associateWith { emptySet() })
        }

        override suspend fun deletingAll(erase: suspend () -> Boolean): Boolean = erase()

        override suspend fun choose(pick: PickResult): Choice = Choice.Refused(GrantCheck.TREE)

        override fun changed() = Unit
    }

    private var now = 1_000L
    private var ids = 0
    private val rows = MemoryRows()
    private val store = testStore(CustomizationContext.Owner, rows, { now }, { "id${++ids}" })
    private val desk = SuggestionDesk(store)
    private val sharesScope = CoroutineScope(Job())
    private val shares by lazy { ShareCache(temporary.newFolder(ShareCache.FOLDER), { now }, sharesScope, Dispatchers.Unconfined) }
    private val log = object : CustomizationsLog {
        override fun failure(error: Throwable) = throw AssertionError(error)

        override fun note(note: CustomizationNote) = Unit
    }
    private val folder = RecordingFolder()

    // What the model's "Draft it" gets from its drafter, which a test sets.
    private var drafting: DraftStaging? = null
    private val draftedOffers = mutableListOf<String>()
    private val preferences = LearningSwitch(MemorySettings.store())
    private val model by lazy {
        CustomizationsModel(store, desk, SkillDrafter { offer -> drafting.also { draftedOffers += offer } }, preferences, shares, log, folder, ComposerHandoff())
    }
    private val state get() = model.state.value

    @Test
    fun reviewShowsAutomaticRoutesAndRemovesTheSelectedOne() = runTest {
        model.refresh()
        assertEquals(false, state.autoRoutes)
        model.learning.setAutoRoutes(true)
        preferences.routes.learn("signer", listOf(dev.kestrel.agent.guidance.RouteDraft("example.notes", "Notes", "tap \"Archive\"", "1", "en")))
        model.refresh()
        assertEquals(true, state.autoRoutes)
        model.learning.forgetRoute(state.learnedRoutes.single())
        assertTrue(state.learnedRoutes.isEmpty())
        assertTrue(preferences.routes.all().isEmpty())
    }

    @After
    fun cancelShares() = sharesScope.cancel()

    private suspend fun save(path: String, text: String, item: String? = null, base: String? = null) =
        store.save(OwnEdit(item, path, text, base)) as ChangeResult.Done

    private suspend fun usage(id: String, payload: String) = rows.write { it.putUsage(UsageRow(id, payload.encodeToByteArray())) }

    // An entry's or a route line's usage row with [failed] failed runs, in EntryUsage's stored shape.
    private suspend fun lineFailed(item: String, line: String, failed: Int = 3) =
        usage("usage-${++ids}", """{"item":"$item","line":"${UseRows.lineFingerprint(line)}","provenance":"learned","proposals":0,"strikes":$failed}""")

    // An item's own usage row with [failed] failed runs, in ItemUsage's stored shape.
    private suspend fun itemFailed(item: String, failed: Int = 3) = usage("usage-${++ids}", """{"of":"$item","provenance":"owner","strikes":$failed}""")

    // A routine that its replays turned off at [step], in ItemUsage's stored shape.
    private suspend fun routineOff(item: String, step: Int) =
        usage("usage-${++ids}", """{"of":"$item","provenance":"owner","replays":{"failedInRow":2,"off":{"step":$step,"at":$now}}}""")

    // The removals' row with [records], each in StoredRemoval's stored shape.
    private suspend fun removals(vararg records: String) = usage(UsageIds.REMOVALS, """{"removals":[${records.joinToString(",")}],"dueFolders":[]}""")

    private fun removedLine(id: String, item: String, path: String, line: String) =
        """{"id":"$id","kind":"entry","item":"$item","path":"$path","line":"$line","files":null,"ignored":null,"removed":$now}"""

    private fun removedSkill(id: String, name: String) = """{"id":"$id","kind":"skill","item":"gone","path":"skills/$name/SKILL.md","line":null,""" +
        """"files":[{"path":"skills/$name/SKILL.md","bytes":"${Base64.getEncoder().encodeToString(skill(name).encodeToByteArray())}","private":true}],"ignored":null,"removed":$now}"""

    private fun skill(name: String) = "---\nname: $name\ndescription: The $name skill.\n---\nSteps.\n"

    // A skill offer's draft, staged as a drafted skill's group of two pending candidates.
    private suspend fun drafted(name: String = "Fixtures open"): DraftStaging.Staged {
        val recording = Recording("Open the fixtures' button", listOf(RoutineStep(Tools.TAP, key = "open", label = "\"Open\"")), SIGNATURE)
        val offer = desk.offerSkill(SIGNATURE, recording, null)!!
        val draft = SkillDraft(name, "Opens the fixtures' button.", "Tap Open in Kestrel fixtures.", routine(name), SIGNATURE)
        return desk.stageDraft(offer.id, draft) as DraftStaging.Staged
    }

    private fun routine(name: String) = Routine(name, listOf("open the fixtures button", "press open in fixtures"), emptyList(), listOf(RoutineStep(Tools.TAP, key = "open", label = "\"Open\"")), 900)

    private fun entryLine(path: String, text: String) = ItemLines.of(path, text.encodeToByteArray()).entries.single()

    // Behaviour 2: the Review tab lists the pending candidates' groups (a drafted skill's by its sentence), the suggestions,
    // "May be out of date", the stopped routines and the removals, in that order, each with what the screen says of it.
    @Test
    fun theReviewListsGroupsSuggestionsOutOfDateStoppedRoutinesAndRemovalsInThatOrder() = runTest {
        val memory = save(MEMORY, "- bike = shed\n")
        lineFailed(memory.item, entryLine(MEMORY, "- bike = shed\n"), failed = 4)
        val viber = save(VIBER, ROUTINE)
        routineOff(viber.item, step = 4)
        removals(removedLine("r1", memory.item, MEMORY, "- gate = blue"))
        drafted()
        val first = desk.proposeMemory(listOf(MemoryDraft("- mom → contact Mama"))).single()
        now += 1
        val second = desk.proposeMemory(listOf(MemoryDraft("- dad → contact Tata"))).single()

        model.refresh()

        val review = state.review
        assertEquals(
            listOf(ReviewPart.Candidates::class, ReviewPart.Waiting::class, ReviewPart.Outdated::class, ReviewPart.Stopped::class, ReviewPart.Removed::class),
            review.map { it::class },
        )
        val group = (review[0] as ReviewPart.Candidates).group
        assertEquals("Drafted skill Fixtures open, 2 files", group.title)
        assertTrue(group.drafted)
        assertEquals(listOf(first.id, second.id), (review[1] as ReviewPart.Waiting).suggestions.map { it.id })
        val outdated = (review[2] as ReviewPart.Outdated).unit
        assertEquals(UnitKind.ENTRY to 4, outdated.kind to outdated.failedRuns)
        assertEquals(4, (review[3] as ReviewPart.Stopped).routine.step)
        assertEquals("- gate = blue", (review[4] as ReviewPart.Removed).removal.text)
        assertEquals(true, state.suggesting)
    }

    // Behaviour 3: Keep, "Turn on again" and "Put back" go to the store, and the tab reads it again; "Put back" of a skill
    // whose name an active skill took says so, and "Approve all" of a drafted routine that an approved routine overlaps
    // by now says that.
    @Test
    fun keepTurnOnAndPutBackGoToTheStoreAndNameTakenAndOverlapsSaySo() = runTest {
        val memory = save(MEMORY, "- bike = shed\n")
        lineFailed(memory.item, entryLine(MEMORY, "- bike = shed\n"))
        val viber = save(VIBER, ROUTINE)
        routineOff(viber.item, step = 2)
        removals(removedLine("r1", memory.item, MEMORY, "- gate = blue"), removedSkill("r2", "photos"))
        save("skills/photos/SKILL.md", skill("photos"))
        model.refresh()
        assertEquals(1, state.learning!!.outOfDate.size)
        assertEquals(0, StoreGuidance(store, store.pin(), LearningScope.FULL).routines().size)

        model.learning.keep(state.learning!!.outOfDate.single().unit)
        model.learning.turnOn(viber.item)
        model.learning.putBack("r1")

        assertEquals(0, state.learning!!.outOfDate.size)
        assertEquals(0, state.learning!!.stopped.size)
        assertEquals(1, StoreGuidance(store, store.pin(), LearningScope.FULL).routines().size)
        assertEquals(listOf("r2"), state.learning!!.removals.map { it.id })
        assertEquals(2, store.memory().single().entries.size)
        assertNull(state.message)

        model.learning.putBack("r2")

        assertEquals(CustomizationTexts.NAME_TAKEN, state.message)
        assertEquals(listOf("r2"), state.learning!!.removals.map { it.id })

        drafted("Viber late")
        model.refresh()
        model.approveAll(state.groups.single())

        assertTrue(state.message!!.endsWith(CustomizationTexts.OVERLAPS))
    }

    // Behaviour 4: Delete on an out-of-date entry, route line and skill runs each one's deletion: the entry by the owner's
    // revision without it, the route line by his revision of its app file without it, and the skill as the Skills tab's
    // Delete; an item that changed since the tab showed it is left as it is, and the screen says so.
    @Test
    fun deleteRunsEachUnitsDeletionAndAChangedItemSaysSo() = runTest {
        val memory = save(MEMORY, "- bike = shed\n- gate = blue\n")
        lineFailed(memory.item, entryLine(MEMORY, "- bike = shed\n"))
        val line = RouteLines.line("tap \"Chats\"", null, null)
        val app = save(APP, RouteLines.withRoute(RouteLines.withRoute(null, TELEGRAM, line), TELEGRAM, RouteLines.line("tap \"Calls\"", null, null)))
        lineFailed(app.item, line)
        val photos = save("skills/photos/SKILL.md", skill("photos"))
        itemFailed(photos.item)
        model.refresh()
        val (entry, route, skill) = state.learning!!.outOfDate.sortedBy { it.kind }

        // Each item changes after the tab read the store, so each deletion leaves it as it is and says so.
        save(MEMORY, "- bike = shed\n- gate = green\n", memory.item, memory.revision)
        model.learning.deleteOutOfDate(entry)
        assertEquals(CustomizationTexts.CHANGED, state.message)
        save(APP, store.itemDetail(app.item)!!.text!! + "\nTake the train.\n", app.item, app.revision)
        model.learning.deleteOutOfDate(route)
        assertEquals(CustomizationTexts.CHANGED, state.message)
        save("skills/photos/references/a.md", "A.\n")
        model.learning.deleteOutOfDate(skill)
        assertEquals(CustomizationTexts.SKILL_CHANGED, state.message)
        assertEquals(listOf(entryLine(MEMORY, "- bike = shed\n"), entryLine(MEMORY, "- gate = green\n")), entries())
        assertEquals(2, routes().size)
        assertEquals(2, store.view().items.count { it.path.startsWith("skills/photos/") })

        model.refresh()
        val (entryNow, routeNow, skillNow) = state.learning!!.outOfDate.sortedBy { it.kind }
        model.learning.deleteOutOfDate(entryNow)
        model.learning.deleteOutOfDate(routeNow)
        model.learning.deleteOutOfDate(skillNow)

        assertNull(state.message)
        assertEquals(listOf(entryLine(MEMORY, "- gate = green\n")), entries())
        assertEquals(listOf(RouteLines.line("tap \"Calls\"", null, null)), routes())
        assertTrue(store.view().items.none { it.path.startsWith("skills/photos/") })
        assertTrue(state.learning!!.outOfDate.isEmpty())
    }

    // Task 9's review, M2: Edit opens each out-of-date unit's editor on the tab that lists its item: an entry's draft at its
    // spot on the Memory tab, a route line's app file on the Instructions tab and a skill's SKILL.md on the Skills tab, as
    // a stopped routine's Edit opens its routine.json there; an entry that its item no longer holds says so.
    @Test
    fun editOpensEachUnitsEditorOnTheTabOfItsItemAndAGoneEntrySaysSo() = runTest {
        val memory = save(MEMORY, "- bike = shed\n- gate = blue\n")
        lineFailed(memory.item, entryLine(MEMORY, "- gate = blue\n"))
        val line = RouteLines.line("tap \"Chats\"", null, null)
        val app = save(APP, RouteLines.withRoute(null, TELEGRAM, line))
        lineFailed(app.item, line)
        val photos = save("skills/photos/SKILL.md", skill("photos"))
        itemFailed(photos.item)
        val viber = save(VIBER, ROUTINE)
        routineOff(viber.item, step = 1)
        model.refresh()
        val (entry, route, skill) = state.learning!!.outOfDate.sortedBy { it.kind }

        model.learning.editOutOfDate(entry)

        assertEquals(CustomizationsTab.MEMORY, state.tab)
        assertNull(state.open)
        assertEquals(mapOf(EntryKey(memory.item, memory.revision, 1) to entryLine(MEMORY, "- gate = blue\n").removePrefix("- ")), state.entryDrafts)

        val opened = listOf(route, skill).map { unit ->
            model.learning.editOutOfDate(unit)
            state.tab to (state.open as OpenPart.Item).summary.id
        }
        model.learning.editRoutine(state.learning!!.stopped.single())

        assertEquals(listOf(CustomizationsTab.INSTRUCTIONS to app.item, CustomizationsTab.SKILLS to photos.item), opened)
        assertEquals(CustomizationsTab.SKILLS to viber.item, state.tab to (state.open as OpenPart.Item).summary.id)
        assertNull(state.message)

        save(MEMORY, "- bike = shed\n", memory.item, memory.revision)
        model.refresh()
        model.learning.editOutOfDate(entry)

        assertEquals(CustomizationTexts.CHANGED, state.message)
    }

    // Task 9's review, M2: "Draft it" on the Review tab: a staged draft shows the Review tab, an offer that went and a draft
    // that failed each say so, and the tab stays where it was.
    @Test
    fun draftItShowsTheReviewTabOrSaysThatTheOfferWentOrTheDraftFailed() = runTest {
        model.refresh()
        val outcomes = listOf(DraftStaging.Staged("group-1", 2, "Fixtures open"), DraftStaging.Gone, null).map { result ->
            model.select(CustomizationsTab.SKILLS)
            drafting = result
            model.learning.draft("offer-1")
            state.tab to state.message
        }

        assertEquals(
            listOf(
                CustomizationsTab.REVIEW to null,
                CustomizationsTab.SKILLS to CustomizationTexts.SUGGESTION_GONE,
                CustomizationsTab.SKILLS to ConversationTexts.SKILL_NOT_DRAFTED,
            ),
            outcomes,
        )
        assertEquals(listOf("offer-1", "offer-1", "offer-1"), draftedOffers)
    }
    private suspend fun entries() = store.view().items.single { it.path == MEMORY }.let { ItemLines.of(MEMORY, store.itemDetail(it.id)!!.text!!.encodeToByteArray()).entries }

    private suspend fun routes() = RouteLines.lines(store.view().items.single { it.path == APP }.let { store.itemDetail(it.id)!!.text!! })

    private companion object {
        const val MEMORY = "memory/owner.md"
        const val VIBER = "skills/viber-late/routine.json"
        const val TELEGRAM = "org.telegram.messenger"
        const val APP = "instructions/apps/org.telegram.messenger.instructions.md"
        const val SIGNATURE = "fixtures.open.button"
        val ROUTINE = RoutineFormat.write(Routine("Viber late", listOf("tell viber late"), emptyList(), listOf(RoutineStep("back")), 1L)).decodeToString()
    }
}
