package dev.kestrel.app.customization.screen

import dev.kestrel.agent.guidance.CustomizationContext
import dev.kestrel.agent.memory.Routine
import dev.kestrel.agent.memory.RoutineStep
import dev.kestrel.agent.memory.Slot
import dev.kestrel.agent.memory.SlotType
import dev.kestrel.app.agent.MemorySettings
import dev.kestrel.app.conversation.ComposerHandoff
import dev.kestrel.app.customization.LearningSwitch
import dev.kestrel.app.customization.SkillDrafter
import dev.kestrel.app.customization.folder.CustomizationsFolder
import dev.kestrel.app.customization.transfer.ShareCache
import dev.kestrel.customization.folder.Choice
import dev.kestrel.customization.folder.FolderState
import dev.kestrel.customization.folder.FolderStatus
import dev.kestrel.customization.folder.GrantCheck
import dev.kestrel.customization.folder.PickResult
import dev.kestrel.customization.format.RoutineFormat
import dev.kestrel.customization.learning.SuggestionDesk
import dev.kestrel.customization.store.ChangeResult
import dev.kestrel.customization.store.CustomizationStore
import dev.kestrel.customization.store.LineOrigin
import dev.kestrel.customization.store.OwnEdit
import dev.kestrel.customization.store.Privacy
import dev.kestrel.customization.testing.MemoryRows
import dev.kestrel.customization.testing.testStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.zip.ZipInputStream

/** The Skills tab's actions (spec 22.3.7, 22.3.8 and 22.6.3; plan 8F, Task 7), on a store in memory. */
class SkillsPartTest {
    @get:Rule
    val temporary = TemporaryFolder()

    // A context's folder that records each deletion that runs through it, with the bytes that it keeps as ignored.
    private class RecordingFolder : CustomizationsFolder {
        var status = FolderStatus.NONE
        val deletions = mutableListOf<Set<String>>()

        override suspend fun status(): FolderStatus = status

        override suspend fun deletingItems(items: Set<String>, delete: suspend (Map<String, Set<String>>) -> Boolean): Boolean {
            deletions += items
            return delete(items.associateWith { setOf("folder-bytes") })
        }

        override suspend fun deletingAll(erase: suspend () -> Boolean): Boolean = erase()

        override suspend fun choose(pick: PickResult): Choice = Choice.Refused(GrantCheck.TREE)

        override fun changed() = Unit
    }

    private var ids = 0
    private val store = testStore(CustomizationContext.Owner, MemoryRows(), { 1_000L }, { "id${++ids}" })
    private val sharesScope = CoroutineScope(Job())
    private val shares by lazy { ShareCache(temporary.newFolder(ShareCache.FOLDER), { 1_000L }, sharesScope, Dispatchers.Unconfined) }
    private val log = object : CustomizationsLog {
        override fun failure(error: Throwable) = throw AssertionError(error)

        override fun note(note: CustomizationNote) = Unit
    }
    private val folder = RecordingFolder()
    private val handoff = ComposerHandoff()
    private val model by lazy { CustomizationsModel(store, SuggestionDesk(store), SkillDrafter { null }, LearningSwitch(MemorySettings.store()), shares, log, folder, handoff) }
    private val state get() = model.state.value

    @After
    fun cancelShares() = sharesScope.cancel()

    private suspend fun save(path: String, text: String, privacy: Privacy = Privacy.INHERIT) =
        store.kestrelWrites { it.commit(OwnEdit(null, path, text, null), privacy, LineOrigin.OWNER) } as ChangeResult.Done

    private fun skill(name: String, fields: String = "") = "---\nname: $name\ndescription: The $name skill.\n$fields---\nSteps.\n"

    // The skill folder [name]'s members as the Skills tab shows them (SkillFolder.members), which a deletion checks.
    private suspend fun members(name: String) = store.skills.folders().single { it.name == name }.members

    // Spec 22.3.8 (plan 8F, "Changes to the design" 18): "Delete", which the tab asked about first, deletes the folder's
    // members at the revisions that the tab showed through the folder's deletion, and names the plain copies when a folder
    // is chosen; a folder that changed since the tab showed it stays, and the screen says so.
    @Test
    fun deleteDeletesTheShownMembersThroughTheFolderOrSaysTheSkillChanged() = runTest {
        save("skills/photos/SKILL.md", skill("photos"))
        save("skills/photos/references/a.md", "A.\n")
        save("skills/maps/SKILL.md", skill("maps"))
        val file = save("skills/maps/references/b.md", "B.\n")
        folder.status = FolderStatus(FolderState.READY, unreachable = false, holdings = emptyMap(), notUsed = emptyList(), left = 0, readmeIncomplete = false)
        model.refresh()
        model.skills.open("photos")
        val photos = members("photos")

        assertEquals("Delete the skill photos and its files?", CustomizationTexts.deleteSkillQuestion("photos"))
        model.skills.delete("photos")

        assertEquals(listOf(photos.keys), folder.deletions)
        assertEquals(listOf("maps"), state.skills.map { it.name })
        assertNull(state.open)
        assertEquals("Delete skills/photos/ in your file manager to remove the plain copies.", state.message)
        model.skills.open("maps")
        store.save(OwnEdit(file.item, "skills/maps/references/b.md", "Changed.\n", file.revision))

        model.skills.delete("maps")

        assertEquals(CustomizationTexts.SKILL_CHANGED, state.message)
        assertEquals("maps", (state.open as OpenPart.Skill).name)
        assertEquals(2, members("maps").size)
    }

    // Spec 22.3.8 and 22.6.3 (plan 8F, "Changes to the design" 6): "Share" writes one zip named after the skill and names
    // each file that it left out; "Run" offers `/name ` to the conversation screen inside Kestrel's process and shows
    // that screen; a routine's folder alone has no "Run", and a typed start of it offers nothing.
    @Test
    fun shareWritesOneZipAndNamesWhatItLeftOutAndRunOffersTheSkillsName() = runTest {
        save("skills/photos/SKILL.md", skill("photos"))
        save("skills/photos/references/a.md", "A.\n")
        save("skills/photos/references/mine.md", "Mine.\n", Privacy.PRIVATE)
        save("skills/viber-late/routine.json", ROUTINE)
        model.refresh()
        val zips = mutableListOf<File>()

        model.skills.share("photos") { zip -> zips += zip; "address" }

        val zip = zips.single()
        assertTrue(zip.name.startsWith("photos-"))
        val names = ZipInputStream(zip.inputStream()).use { input -> generateSequence { input.nextEntry }.map { it.name }.toList() }
        assertEquals(listOf("skills/photos/SKILL.md", "skills/photos/references/a.md"), names)
        assertEquals("Not in the share: skills/photos/references/mine.md (kept only in Kestrel's encrypted store).", state.message)
        assertEquals(zip, (state.share as PendingShare.Ready).file)

        var shown = 0
        model.skills.run("photos") { shown++ }
        assertEquals("/photos ", handoff.take())
        assertEquals(1, shown)
        val (photos, routine) = state.skills
        assertTrue(photos.startable)
        assertFalse(routine.startable)
        model.skills.run("viber-late") { shown++ }
        assertNull(handoff.take())
        assertEquals(1, shown)
        assertEquals(CustomizationTexts.SKILL_CHANGED, state.message)
    }

    private companion object {
        val ROUTINE = RoutineFormat.write(Routine("Viber late", listOf("tell {contact} late"), listOf(Slot("contact", SlotType.CONTACT)), listOf(RoutineStep("back")), 1L)).decodeToString()
    }
}
