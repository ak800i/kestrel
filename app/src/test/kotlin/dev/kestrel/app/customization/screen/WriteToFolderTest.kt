package dev.kestrel.app.customization.screen

import dev.kestrel.agent.guidance.CustomizationContext
import dev.kestrel.agent.guidance.MemoryAuthor
import dev.kestrel.agent.guidance.MemoryChange
import dev.kestrel.agent.guidance.MemoryCheck
import dev.kestrel.agent.guidance.MemorySource
import dev.kestrel.agent.memory.Routine
import dev.kestrel.agent.memory.RoutineStep
import dev.kestrel.app.agent.MemorySettings
import dev.kestrel.app.conversation.ComposerHandoff
import dev.kestrel.app.customization.LearningSwitch
import dev.kestrel.app.customization.SkillDrafter
import dev.kestrel.app.customization.folder.CustomizationsFolder
import dev.kestrel.app.customization.transfer.ShareCache
import dev.kestrel.customization.conversion.LegacyFact
import dev.kestrel.customization.conversion.MemoryConversion
import dev.kestrel.customization.folder.Choice
import dev.kestrel.customization.folder.FolderState
import dev.kestrel.customization.folder.FolderStatus
import dev.kestrel.customization.folder.GrantCheck
import dev.kestrel.customization.folder.PickResult
import dev.kestrel.customization.format.Layout
import dev.kestrel.customization.learning.SuggestionDesk
import dev.kestrel.customization.memory.MemoryWriter
import dev.kestrel.customization.store.CustomizationStore
import dev.kestrel.customization.store.LineOrigin
import dev.kestrel.customization.store.OwnEdit
import dev.kestrel.customization.store.Privacy
import dev.kestrel.customization.store.publishable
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
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** "Write to the folder…" (spec 22.5.6 and 22.6.4; plan 8F, Task 8), on a store in memory. */
class WriteToFolderTest {
    @get:Rule
    val temporary = TemporaryFolder()

    // A context's folder in the Ready state that counts the syncs that the screen asks for.
    private class CountingFolder : CustomizationsFolder {
        var syncs = 0

        override suspend fun status(): FolderStatus =
            FolderStatus(FolderState.READY, unreachable = false, holdings = emptyMap(), notUsed = emptyList(), left = 0, readmeIncomplete = false)

        override suspend fun deletingItems(items: Set<String>, delete: suspend (Map<String, Set<String>>) -> Boolean): Boolean = delete(emptyMap())

        override suspend fun deletingAll(erase: suspend () -> Boolean): Boolean = erase()

        override suspend fun choose(pick: PickResult): Choice = Choice.Refused(GrantCheck.TREE)

        override fun changed() {
            syncs++
        }
    }

    private val rows = MemoryRows()
    private var ids = 0
    private val store = testStore(CustomizationContext.Owner, rows, { 1_000L }, { "id${++ids}" })
    private val sharesScope = CoroutineScope(Job())
    private val shares by lazy { ShareCache(temporary.newFolder(ShareCache.FOLDER), { 1_000L }, sharesScope, Dispatchers.Unconfined) }
    private val log = object : CustomizationsLog {
        override fun failure(error: Throwable) = throw AssertionError(error)

        override fun note(note: CustomizationNote) = Unit
    }
    private val folder = CountingFolder()
    private val model by lazy { CustomizationsModel(store, SuggestionDesk(store), SkillDrafter { null }, LearningSwitch(MemorySettings.store()), shares, log, folder, ComposerHandoff()) }
    private val state get() = model.state.value

    @After
    fun cancelShares() = sharesScope.cancel()

    // Spec 22.5.6: the dialog lists every private item with its switch off; one that the gate refuses gets no switch;
    // "Write" publishes only the switched items, asks for one sync, and its sentence names what was written and what
    // stays and why.
    @Test
    fun writePublishesOnlyTheSwitchedItemsAsksForOneSyncAndSaysWhatStays() = runTest {
        rows.legacyFacts = listOf(LegacyFact("gate colour", "blue"), LegacyFact("card", "4111 1111 1111 1111"))
        MemoryConversion(rows, { 1_000L }, { "c${++ids}" }).run()
        val routine = store.skills.saveRoutine(Routine("Viber late", listOf("tell mila late"), emptyList(), listOf(RoutineStep("back")), 1L))
        val writer = MemoryWriter(store)
        writer.apply(writer.check(MemoryChange.Add("tea = green", "notes", MemorySource.OWNER_ASKED)) as MemoryCheck.Ready, MemoryAuthor.KESTREL)
        store.kestrelWrites { it.commit(OwnEdit(null, SECRET, "---\ndescription: b\n---\nThe code is 483920.\n", null), Privacy.PRIVATE, LineOrigin.OWNER) }
        model.refresh()

        model.writeToFolder.open()
        val shown = state.writing!!
        val byPath = shown.items.associate { it.path to it.item }
        listOf(Layout.CONVERTED_FACTS, routine, SECRET).forEach { model.writeToFolder.switch(byPath.getValue(it), on = true) }
        val switched = state.writing!!.on
        model.writeToFolder.write()

        assertEquals(listOf(Layout.CONVERTED_FACTS, SECRET, "memory/notes.md", routine), shown.items.map { it.path })
        assertEquals(emptySet<String>(), shown.on)
        assertEquals(setOf(byPath.getValue(Layout.CONVERTED_FACTS), byPath.getValue(routine)), switched)
        assertEquals(1, folder.syncs)
        assertNull(state.writing)
        assertEquals(listOf(Layout.CONVERTED_FACTS, SECRET, "memory/notes.md"), store.publishable().map { it.path })
        assertEquals(
            "Kestrel writes memory/owner.md, $routine into your folder. " +
                "Saved before 1.2.0: 1 entry stays in Kestrel's encrypted store: 1 with what looks like a secret.",
            state.message,
        )
    }

    // Plan 8F, Task 8's review I1: the sentence after "Write" names only what the dialog showed. A memory file that came
    // to define a key of the facts item after the dialog opened changes what may move, so nothing of the item is written
    // and the sentence says that it changed; it never reports the shown plan's staying entries for another plan.
    @Test
    fun aFactsItemWhoseMemoryChangedAfterTheDialogOpenedIsNotWritten() = runTest {
        rows.legacyFacts = listOf(LegacyFact("gate colour", "blue"), LegacyFact("card", "4111 1111 1111 1111"))
        MemoryConversion(rows, { 1_000L }, { "c${++ids}" }).run()
        model.refresh()

        model.writeToFolder.open()
        val facts = state.writing!!.items.single { it.path == Layout.CONVERTED_FACTS }
        model.writeToFolder.switch(facts.item, on = true)
        store.save(OwnEdit(null, "memory/a.md", "- gate colour = red\n", null))
        val before = store.view().items.map { it.path to it.approved }
        model.writeToFolder.write()

        assertEquals(before, store.view().items.map { it.path to it.approved })
        assertEquals(0, folder.syncs)
        assertEquals(
            "Kestrel wrote nothing into your folder. " +
                "Changed while you looked, so nothing of it was written: Saved before 1.2.0. Open Write to the folder… again.",
            state.message,
        )
    }

    private companion object {
        const val SECRET = "instructions/b.instructions.md"
    }
}
