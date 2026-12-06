package dev.kestrel.app.customization.screen

import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.saveable.LocalSaveableStateRegistry
import androidx.compose.runtime.saveable.SaveableStateRegistry
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.Density
import androidx.room.Room
import androidx.test.platform.app.InstrumentationRegistry
import dev.kestrel.agent.guidance.CustomizationContext
import dev.kestrel.agent.guidance.MemoryEntry
import dev.kestrel.agent.guidance.RouteDraft
import dev.kestrel.agent.memory.Routine
import dev.kestrel.agent.memory.RoutineStep
import dev.kestrel.agent.memory.Slot
import dev.kestrel.agent.memory.SlotType
import dev.kestrel.app.R
import dev.kestrel.app.conversation.ComposerHandoff
import dev.kestrel.app.customization.LegacyKeys
import dev.kestrel.app.customization.RoomCustomizationRows
import dev.kestrel.app.customization.SkillDrafter
import dev.kestrel.app.customization.folder.CustomizationsFolder
import dev.kestrel.app.customization.transfer.ShareCache
import dev.kestrel.customization.conversion.LegacyFact
import dev.kestrel.customization.conversion.LegacyRouteNote
import dev.kestrel.customization.conversion.MemoryConversion
import dev.kestrel.customization.format.RoutineFormat
import dev.kestrel.customization.format.RoutineText
import dev.kestrel.customization.routes.SuggestionDesk
import dev.kestrel.customization.store.ChangeResult
import dev.kestrel.customization.store.CustomizationStore
import dev.kestrel.customization.store.ItemKind
import dev.kestrel.customization.store.LineOrigin
import dev.kestrel.customization.store.OwnEdit
import dev.kestrel.customization.store.Privacy
import dev.kestrel.customization.store.StagedFile
import dev.kestrel.privacy.PrivacyStore
import dev.kestrel.privacy.crypto.AesGcmFieldCipher
import dev.kestrel.privacy.crypto.KeystoreErasableKey
import dev.kestrel.privacy.customizations.CustomizationArchiveStore
import dev.kestrel.privacy.db.KestrelDatabase
import dev.kestrel.privacy.settings.SettingsStore
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.io.File

/**
 * The review's compare and set through the screen (spec 22.3.4; plan 8C), the Memory tab and the suggestions (plan 8E), on
 * kestrel-api37: a store in a database in memory under a test key, never the owner's, and made-up texts only. The race
 * happens in a known order: the screen shows the candidate, the item's approved revision changes, and then the owner taps
 * "Approve".
 */
class CustomizationsScreenTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val alias = "kestrel.test.customizations.${System.nanoTime()}"
    private val settingsAlias = "$alias.settings"
    private val database = Room.inMemoryDatabaseBuilder(context, KestrelDatabase::class.java).build()
    private val settings = SettingsStore(database.settingsDao(), AesGcmFieldCipher { KeystoreErasableKey.of(settingsAlias).get() })
    private val rows = RoomCustomizationRows(CustomizationArchiveStore(database.customizationDao(), PrivacyStore.transactionsOf(database), KeystoreErasableKey.of(alias), settings))
    private val store = CustomizationStore(CustomizationContext.Owner, rows, System::currentTimeMillis)
    private val scope = MainScope()
    private val shareFolder = File(context.cacheDir, "test-customization-shares-${System.nanoTime()}")
    private val failures = mutableListOf<String>()
    private val log = object : CustomizationsLog {
        override fun failure(error: Throwable) {
            failures += error.javaClass.name
        }

        override fun note(note: CustomizationNote) = Unit
    }

    @After
    fun cleanUp() {
        scope.cancel()
        database.close()
        KeystoreErasableKey.of(alias).erase()
        KeystoreErasableKey.of(settingsAlias).erase()
        shareFolder.deleteRecursively()
    }

    private fun text(id: Int, vararg args: Any): String = compose.activity.getString(id, *args)

    // The activity's own binding of the buttons (CustomizationsActions.of), with the actions in a scope that outlives the
    // composition, as the activity's view model's, and nothing for the platform's pickers and share; a skill's share
    // writes its zip as the activity's view model does, with an address that no sheet opens.
    private fun actions(model: CustomizationsModel) = CustomizationsActions.of(
        model,
        { action -> scope.launch { model.guarded(action) } },
        CustomizationsPlatform(
            back = {},
            share = {},
            shareSkill = { name -> scope.launch { model.guarded { skills.share(name) { "content://kestrel.test/share" } } } },
            openConversation = {},
            importZip = {},
            importFolder = {},
            export = {},
            chooseFolder = {},
        ),
    )

    // The screen with the model that the activity's view model builds, over this test's store: its desk, no folder.
    private fun model() = CustomizationsModel(store, SuggestionDesk(store), SkillDrafter { null }, ShareCache(shareFolder, System::currentTimeMillis, scope), log, CustomizationsFolder.NONE, ComposerHandoff())

    private fun show(model: CustomizationsModel, registry: SaveableStateRegistry? = null) {
        runBlocking { model.refresh() }
        compose.setContent {
            MaterialTheme {
                val state by model.state.collectAsState()
                if (registry == null) {
                    CustomizationsApp(state, actions(model))
                } else {
                    CompositionLocalProvider(LocalSaveableStateRegistry provides registry) { CustomizationsApp(state, actions(model)) }
                }
            }
        }
    }

    private fun shows(text: String, substring: Boolean = false): Boolean = compose.onAllNodesWithText(text, substring = substring).fetchSemanticsNodes().isNotEmpty()

    @Test
    fun anApprovalOfAFileWhoseBaseChangedWhileItWasShownChangesNothing() {
        val first = runBlocking { store.save(OwnEdit(null, TRAVEL, A, base = null)) } as ChangeResult.Done
        runBlocking { store.stage("b.zip", listOf(StagedFile(TRAVEL, B.encodeToByteArray()))) }
        val model = CustomizationsModel(store, SuggestionDesk(store), SkillDrafter { null }, ShareCache(shareFolder, System::currentTimeMillis, scope), log, CustomizationsFolder.NONE, ComposerHandoff())
        runBlocking { model.refresh() }
        compose.setContent {
            MaterialTheme {
                val state by model.state.collectAsState()
                CustomizationsApp(state, actions(model))
            }
        }

        compose.onNodeWithText(text(R.string.customizations_review, 1)).performClick()
        compose.onNodeWithText(TRAVEL).performClick()
        compose.waitUntil(5_000) { model.state.value.open is OpenPart.Candidate }
        val meanwhile = runBlocking { store.save(OwnEdit(first.item, TRAVEL, C, base = first.revision)) } as ChangeResult.Done
        compose.onNodeWithText(text(R.string.customizations_approve)).performClick()
        compose.waitUntil(5_000) { model.state.value.message != null }

        compose.onNodeWithText(CustomizationTexts.CHANGED).assertIsDisplayed()
        assertEquals(meanwhile.revision, runBlocking { store.view() }.items.single().approved)
        assertEquals(listOf(TRAVEL), runBlocking { store.view() }.pending.map { it.path })

        // The screen shows the candidate again against the approved revision now, and "Approve" sends the ref that it
        // shows: a screen that sent the list's staged ref, whose base is the old revision, would be refused again.
        compose.onNodeWithText(CustomizationTexts.BASE_OUTDATED).assertIsDisplayed()
        compose.onNodeWithText(text(R.string.customizations_ok)).performClick()
        compose.waitUntil(5_000) { model.state.value.message == null }
        compose.onNodeWithText(text(R.string.customizations_approve)).performClick()
        compose.waitUntil(5_000) { model.state.value.open == null }

        val after = runBlocking { store.view() }
        assertNotEquals(meanwhile.revision, after.items.single().approved)
        assertEquals(B, runBlocking { store.itemDetail(after.items.single().id) }?.text)
        assertEquals(emptyList<String>(), after.pending.map { it.path })
        assertEquals(emptyList<String>(), failures)
    }

    // Spec 22.3.7 and 22.3.4 (plan 8C): a reference opens its file rendered and as source, and the review shows a candidate
    // rendered on its "Rendered".
    @Test
    fun aFileShowsRenderedAndAsSourceAndACandidateRendered() {
        val saved = runBlocking { store.save(OwnEdit(null, TRAVEL, TRIPS, base = null)) } as ChangeResult.Done
        runBlocking { store.stage("c.zip", listOf(StagedFile(PACKING, PACKING_TEXT.encodeToByteArray()))) }
        val model = CustomizationsModel(store, SuggestionDesk(store), SkillDrafter { null }, ShareCache(shareFolder, System::currentTimeMillis, scope), log, CustomizationsFolder.NONE, ComposerHandoff())
        runBlocking { model.openReference(TRAVEL, saved.revision) }
        compose.setContent {
            MaterialTheme {
                val state by model.state.collectAsState()
                CustomizationsApp(state, actions(model))
            }
        }

        compose.onNodeWithText("Trips with Ana").assertIsDisplayed()
        compose.onNodeWithText(TRIPS).assertExists()
        compose.onNodeWithText(text(R.string.customizations_all_files)).performClick()
        compose.onNodeWithText(text(R.string.customizations_review, 1)).performClick()
        compose.onNodeWithText(PACKING).performClick()
        compose.waitUntil(5_000) { model.state.value.open is OpenPart.Candidate }
        compose.onNodeWithText(text(R.string.customizations_rendered)).performClick()

        compose.onNodeWithText("Packing list").assertIsDisplayed()
        assertEquals(emptyList<String>(), failures)
    }

    // Plan 8D, the fix round after Task 9, D: with the font at twice its size and no folder chosen, the folder's one line
    // leaves the room for the list, and the review's "Approve" is on the screen once the page scrolls to it.
    @Test
    fun withTheFontAtTwiceItsSizeTheListAndApproveAreReachable() {
        runBlocking { store.save(OwnEdit(null, TRAVEL, A, base = null)) }
        runBlocking { store.stage("b.zip", listOf(StagedFile(TRAVEL, B.encodeToByteArray()))) }
        val model = CustomizationsModel(store, SuggestionDesk(store), SkillDrafter { null }, ShareCache(shareFolder, System::currentTimeMillis, scope), log, CustomizationsFolder.NONE, ComposerHandoff())
        runBlocking { model.refresh() }
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale = 2f)) {
                MaterialTheme {
                    val state by model.state.collectAsState()
                    CustomizationsApp(state, actions(model))
                }
            }
        }

        compose.onAllNodesWithText(TRAVEL).onFirst().assertIsDisplayed()
        compose.onNodeWithText(text(R.string.customizations_review, 1)).performClick()
        compose.onNodeWithText(TRAVEL).performClick()
        compose.waitUntil(5_000) { model.state.value.open is OpenPart.Candidate }
        compose.onNodeWithText(text(R.string.customizations_approve)).performScrollTo().assertIsDisplayed().performClick()
        compose.waitUntil(5_000) { model.state.value.open == null }

        assertEquals(B, runBlocking { store.itemDetail(store.view().items.single().id) }?.text)
        assertEquals(emptyList<String>(), failures)
    }

    // Spec 22.3.7: the Memory tab lists a file's entries with its lock, and adds an entry.
    @Test
    fun theMemoryTabShowsEntriesWithTheLockAndAddsOne() {
        runBlocking { store.commitKestrel(OwnEdit(null, "memory/owner.md", "- gate = blue\n", null), Privacy.PRIVATE, LineOrigin.OWNER) }
        show(model())
        compose.onNodeWithText(text(R.string.customizations_tab_memory)).performClick()

        compose.onNodeWithText("gate = blue").assertIsDisplayed()
        compose.onNodeWithText("🔒 " + CustomizationTexts.PRIVATE).assertIsDisplayed()
        compose.onNodeWithText(CustomizationTexts.ADD_ENTRY).performTextInput("mom → contact Mama")
        compose.onAllNodesWithText(CustomizationTexts.ADD)[0].performClick()

        compose.waitUntil(5_000) { runBlocking { store.memory().any { file -> MemoryEntry.Alias("mom", "contact Mama") in file.entries } } }
        assertEquals(emptyList<String>(), failures)
    }

    // Review round 2: the Memory tab's texts, an entry that the owner edits and a secret that he types and has not saved,
    // never enter the saved state, which Android writes outside Kestrel's encrypted store; the model holds them.
    @Test
    fun theMemoryTabsTextsNeverEnterTheSavedState() {
        runBlocking { store.commitKestrel(OwnEdit(null, "memory/owner.md", "- $ENTRY_KEY = $ENTRY_VALUE\n", null), Privacy.PRIVATE, LineOrigin.OWNER) }
        val registry = SaveableStateRegistry(restoredValues = null) { true }
        val model = model()
        show(model, registry)
        compose.onNodeWithText(text(R.string.customizations_tab_memory)).performClick()
        compose.onNodeWithText(CustomizationTexts.EDIT).performClick()
        compose.onNodeWithText("$ENTRY_KEY = $ENTRY_VALUE").performTextInput(" $UNSAVED")
        compose.onNodeWithText(CustomizationTexts.ADD_ENTRY).performTextInput(UNSAVED_NEW)
        compose.waitForIdle()

        val saved = compose.runOnIdle { registry.performSave() }.toString()

        assertTrue(model.state.value.entryDrafts.values.any { UNSAVED in it })
        assertTrue(model.state.value.entryDrafts.values.any { UNSAVED_NEW in it })
        assertFalse(ENTRY_VALUE in saved)
        assertFalse(UNSAVED in saved)
        assertFalse(UNSAVED_NEW in saved)
    }

    // Spec 22.3.7 and 22.8.1: a suggestion on the Review tab, whose label counts it, accepted with one tap.
    @Test
    fun aSuggestionOnTheReviewTabIsAcceptedWithOneTap() {
        val desk = SuggestionDesk(store)
        val draft = RouteDraft("org.telegram.messenger", "Telegram", "tap \"Chats\"", null, null)
        runBlocking { desk.proposeRoutes(listOf(draft)); desk.proposeRoutes(listOf(draft)) }
        show(model())
        compose.onNodeWithText(text(R.string.customizations_review, 1)).performClick()

        compose.onNodeWithText(CustomizationTexts.ACCEPT).performClick()

        compose.waitUntil(5_000) { runBlocking { store.view().items.any { it.path == "instructions/apps/org.telegram.messenger.instructions.md" } } }
        compose.waitUntil(5_000) { shows(text(R.string.customizations_review, 0)) }
        assertEquals(emptyList<String>(), failures)
    }

    // Review round 2: after the conversion, the confirmation of "Delete all customizations" that the screen shows says that
    // the memory and the learned routes go with it, and that only the routines' domain stays.
    @Test
    fun afterTheConversionDeleteAllSaysThatTheMemoryGoesWithIt() {
        runBlocking {
            settings.set(LegacyKeys.FACTS, listOf(LegacyFact("the gate colour", "blue")))
            settings.set(LegacyKeys.ROUTE_NOTES, mapOf("org.telegram.messenger" to listOf(LegacyRouteNote("org.telegram.messenger", "tap \"Chats\"", "1.0", "en-US", 1, 0, 1))))
            assertEquals(emptyList<String>(), MemoryConversion(rows, System::currentTimeMillis).run().unreadable)
        }
        assertTrue(runBlocking { store.view() }.items.any { it.kind == ItemKind.FACTS })
        show(model())

        compose.onNodeWithText(text(R.string.customizations_delete_all)).performScrollTo().performClick()

        compose.onNodeWithText(CustomizationTexts.DELETE_ALL_QUESTION).assertIsDisplayed()
        assertFalse(shows("The aliases, facts, route notes and routines stay", substring = true))
    }

    // Spec 22.3.7 and 22.6.1 (plan 8F, Task 7): the Skills tab shows a skill with its version, its files with their states,
    // and its routine's phrasings and readable steps.
    @Test
    fun theSkillsTabShowsASkillsVersionFilesStatesAndRoutineSteps() {
        runBlocking {
            store.save(OwnEdit(null, PHOTOS, PHOTOS_TEXT, base = null))
            store.save(OwnEdit(null, "skills/photos/references/steps.md", "Steps.\n", base = null))
            store.save(OwnEdit(null, "skills/photos/assets/a.png", "PNG\u0000", base = null))
            store.save(OwnEdit(null, "skills/photos/routine.json", RoutineFormat.write(VIBER).decodeToString(), base = null))
        }
        val model = model()
        show(model)
        compose.onNodeWithText(text(R.string.customizations_tab_skills)).performClick()

        compose.onNodeWithText(PHOTOS_DESCRIPTION).performClick()
        compose.waitUntil(5_000) { model.state.value.open is OpenPart.Skill }

        compose.onNodeWithText(CustomizationTexts.version("3.0")).assertIsDisplayed()
        compose.onNodeWithText("references/steps.md").assertExists()
        compose.onAllNodesWithText(CustomizationTexts.LOADED_WHEN_LINKED).onFirst().assertExists()
        compose.onNodeWithText(CustomizationTexts.KEPT).assertExists()
        compose.onNodeWithText(CustomizationTexts.say(VIBER.phrasings)).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("1. " + RoutineText.steps(VIBER).single()).performScrollTo().assertIsDisplayed()
        assertEquals(emptyList<String>(), failures)
    }

    // Spec 22.3.8 (plan 8F, Task 7): a skill's "Delete" asks once, and its folder leaves the list.
    @Test
    fun aSkillsDeleteAsksOnceAndTheFolderLeavesTheList() {
        runBlocking {
            store.save(OwnEdit(null, PHOTOS, PHOTOS_TEXT, base = null))
            store.save(OwnEdit(null, "skills/photos/references/steps.md", "Steps.\n", base = null))
        }
        val model = model()
        show(model)
        compose.onNodeWithText(text(R.string.customizations_tab_skills)).performClick()
        compose.onNodeWithText(PHOTOS_DESCRIPTION).performClick()
        compose.waitUntil(5_000) { model.state.value.open is OpenPart.Skill }

        compose.onNodeWithText(text(R.string.customizations_delete)).performScrollTo().performClick()
        compose.onNodeWithText(CustomizationTexts.deleteSkillQuestion("photos")).assertIsDisplayed()
        compose.onAllNodesWithText(text(R.string.customizations_delete)).onLast().performClick()

        compose.waitUntil(5_000) { runBlocking { store.view() }.items.isEmpty() }
        compose.waitUntil(5_000) { shows(CustomizationTexts.NO_SKILLS) }
        assertFalse(shows(CustomizationTexts.deleteSkillQuestion("photos")))
        assertFalse(shows(PHOTOS_DESCRIPTION))
        assertEquals(emptyList<String>(), failures)
    }

    // Spec 22.3.8 (plan 8F, Task 7): a skill's share writes its zip, and its last screen names the private file that it
    // left out, and why.
    @Test
    fun aSkillsShareNamesThePrivateFileThatItLeftOut() {
        runBlocking {
            store.save(OwnEdit(null, PHOTOS, PHOTOS_TEXT, base = null))
            store.commitKestrel(OwnEdit(null, MINE, "Mine.\n", base = null), Privacy.PRIVATE, LineOrigin.OWNER)
        }
        val model = model()
        show(model)
        compose.onNodeWithText(text(R.string.customizations_tab_skills)).performClick()
        compose.onNodeWithText(PHOTOS_DESCRIPTION).performClick()
        compose.waitUntil(5_000) { model.state.value.open is OpenPart.Skill }

        compose.onNodeWithText(text(R.string.customizations_share)).performScrollTo().performClick()

        compose.waitUntil(5_000) { model.state.value.share is PendingShare.Ready }
        compose.onNodeWithText("Not in the share: $MINE (kept only in Kestrel's encrypted store).").assertIsDisplayed()
        assertEquals(emptyList<String>(), failures)
    }

    private companion object {
        const val PHOTOS = "skills/photos/SKILL.md"
        const val PHOTOS_DESCRIPTION = "Share photos on a test chat."
        const val PHOTOS_TEXT = "---\nname: photos\ndescription: $PHOTOS_DESCRIPTION\nmetadata:\n  version: \"3.0\"\n---\nRead [the steps](references/steps.md).\n"
        const val MINE = "skills/photos/references/mine.md"
        val VIBER = Routine("Viber late", listOf("tell {contact} late"), listOf(Slot("contact", SlotType.CONTACT)), listOf(RoutineStep("back")), 1L)
        const val ENTRY_KEY = "kestrel test gate"
        const val ENTRY_VALUE = "kestrelsavedstatelamp"
        const val UNSAVED = "kestrelunsavedorchid"
        const val UNSAVED_NEW = "kestrelunsavednewfern"
        const val PACKING = "instructions/packing.instructions.md"
        const val TRIPS = "---\ndescription: Trips.\n---\n# Trips with Ana\n\nBook the train first.\n"
        const val PACKING_TEXT = "---\ndescription: Packing.\n---\n# Packing list\n\nTake a charger.\n"
        const val TRAVEL = "instructions/travel.instructions.md"
        const val A = "---\ndescription: a\n---\nA\n"
        const val B = "---\ndescription: a\n---\nB\n"
        const val C = "---\ndescription: a\n---\nC\n"
    }
}
