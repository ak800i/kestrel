package dev.kestrel.app.customization.folder

import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.kestrel.agent.guidance.CustomizationContext
import dev.kestrel.app.KestrelApplication
import dev.kestrel.app.R
import dev.kestrel.app.conversation.ComposerHandoff
import dev.kestrel.app.customization.LearningSwitch
import dev.kestrel.app.customization.RoomCustomizationRows
import dev.kestrel.app.customization.SkillDrafter
import dev.kestrel.app.customization.screen.CustomizationNote
import dev.kestrel.app.customization.screen.CustomizationsActions
import dev.kestrel.app.customization.screen.CustomizationsApp
import dev.kestrel.app.customization.screen.CustomizationsLog
import dev.kestrel.app.customization.screen.CustomizationsModel
import dev.kestrel.app.customization.screen.CustomizationsPlatform
import dev.kestrel.app.customization.transfer.ShareCache
import dev.kestrel.app.debug.EvaluationSessions
import dev.kestrel.app.debug.OwnerFolderPrecondition
import dev.kestrel.app.debug.ShellFolders
import dev.kestrel.app.voice.VoiceTests
import dev.kestrel.customization.folder.FolderChoice
import dev.kestrel.customization.folder.FolderState
import dev.kestrel.customization.folder.FolderSync
import dev.kestrel.customization.folder.Holding
import dev.kestrel.customization.learning.SuggestionDesk
import dev.kestrel.customization.store.ChangeResult
import dev.kestrel.customization.store.CustomizationStore
import dev.kestrel.customization.store.OwnEdit
import dev.kestrel.customization.testing.MemoryFolderSettings
import dev.kestrel.customization.testing.testStore
import dev.kestrel.privacy.PrivacyStore
import dev.kestrel.privacy.crypto.AesGcmFieldCipher
import dev.kestrel.privacy.crypto.KeystoreErasableKey
import dev.kestrel.privacy.customizations.CustomizationArchiveStore
import dev.kestrel.privacy.db.KestrelDatabase
import dev.kestrel.privacy.settings.SettingsStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.security.SecureRandom

/**
 * The folder on the Customizations screen (main spec 22.3.7, 22.4.1 to 22.4.5; plan 8D), on kestrel-api37 with the picker
 * tapped by the test, in an evaluation context of the test's own (review round 3): its own in-memory database and key,
 * its own folder record and its own test folder, through the screen's production classes. The owner's folder is only kept
 * apart by the choice, read at that moment; nothing of his is chosen, changed or restored.
 */
@RunWith(AndroidJUnit4::class)
class CustomizationsFolderTest {
    // Review round 5, 1: the owner's folder unchosen, before the compose rule and anything else runs.
    @get:Rule(order = 0)
    val noOwnerFolder = NoOwnerFolder()

    @get:Rule(order = 1)
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val graph = (context.applicationContext as KestrelApplication).graph
    private val folders = TestFolders(context)
    private val alias = "kestrel.test.folder-screen.${System.nanoTime()}"
    private val settingsAlias = "$alias.settings"
    private val database = Room.inMemoryDatabaseBuilder(context, KestrelDatabase::class.java).build()
    private val testSettings = SettingsStore(database.settingsDao(), AesGcmFieldCipher { KeystoreErasableKey.of(settingsAlias).get() })
    private val evaluation = CustomizationContext.Evaluation(EvaluationSessions.newId())
    private val store = testStore(
        evaluation,
        RoomCustomizationRows(CustomizationArchiveStore(database.customizationDao(), PrivacyStore.transactionsOf(database), KeystoreErasableKey.of(alias), testSettings)),
        System::currentTimeMillis,
    )
    private val settings = MemoryFolderSettings()
    private val resolver = context.contentResolver
    private val scope = MainScope()
    private val sync = FolderSync(store, settings, SafGrants(resolver), { SafFolder(resolver, it.tree) }, System::currentTimeMillis)
    private val ownerRecord = suspend { OwnerFolderPrecondition.ownerRecord(graph.settings) }
    private val choice = FolderChoice(
        sync, settings, SafGrants(resolver), { SafFolder(resolver, it.tree) }, SafTreeRelations(resolver),
        apart = { listOfNotNull(ownerRecord()?.tree) },
        keep = { setOfNotNull(ownerRecord()?.tree?.uri) },
        newId = { "test-record" },
        random = { size -> ByteArray(size).also(SecureRandom()::nextBytes) },
        ownership = graph.folderOwnership,
    )
    private val folder = ContextFolder(sync, choice) { scope.launch(Dispatchers.IO) { sync.sync() } }
    private val shareFolder = File(context.cacheDir, "test-folder-screen-shares-${System.nanoTime()}")
    private val log = object : CustomizationsLog {
        override fun failure(error: Throwable) = Unit

        override fun note(note: CustomizationNote) = Unit
    }
    private val model = CustomizationsModel(store, SuggestionDesk(store), SkillDrafter { null }, LearningSwitch(testSettings), ShareCache(shareFolder, System::currentTimeMillis, scope), log, folder, ComposerHandoff())
    private var path = ""

    @Before
    fun startClean() {
        folders.start()
        path = folders.make()
    }

    // The test's sync work stops first and is joined (review round 4, C1), then the lease's end releases the test folder's
    // grant through its checked path and deletes the folder.
    @After
    fun cleanUp() {
        try {
            runBlocking { scope.coroutineContext[Job]!!.cancelAndJoin() }
            folders.end()
        } finally {
            scope.cancel()
            database.close()
            KeystoreErasableKey.of(alias).erase()
            KeystoreErasableKey.of(settingsAlias).erase()
            shareFolder.deleteRecursively()
        }
    }

    private fun show() {
        runBlocking { model.refresh() }
        compose.setContent {
            MaterialTheme {
                val state by model.state.collectAsState()
                // "Choose a folder" opens the picker at the test's own folder; TestFolders.pick hands the production choice
                // only a pick whose tree document id is that folder's.
                CustomizationsApp(
                    state,
                    CustomizationsActions.of(
                        model,
                        { action -> scope.launch { model.guarded(action) } },
                        CustomizationsPlatform(back = {}, share = {}, shareSkill = {}, openConversation = {}, importZip = {}, importFolder = {}, export = {}, chooseFolder = {
                            scope.launch(Dispatchers.IO) { folders.pick(path) { pick -> model.chooseFolder(pick) } }
                        }),
                    ),
                )
            }
        }
    }

    private fun shows(text: String): Boolean = compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()

    // Spec 22.4.1 and 22.4.5: "Choose a folder" with the picker's taps; the folder is Ready, an approved file is written
    // into it as a new document, and the screen says which file holds it.
    @Test
    fun choosingAFolderOnTheScreenPublishesIntoIt() {
        runBlocking { store.save(OwnEdit(null, PATH, "---\ndescription: test\n---\nKestrel test lamp.\n", null)) as ChangeResult.Done }
        show()

        compose.onNodeWithText(compose.activity.getString(R.string.customizations_choose_folder)).performClick()
        assertTrue("Ready", VoiceTests.waitUntil(30_000) { settings.value.state == FolderState.READY })
        assertTrue("published", VoiceTests.waitUntil(30_000) { folders.shell("cat ${ShellFolders.quoted("$path/$PATH")} 2>/dev/null").contains("Kestrel test lamp.") })
        // The write's read-back says that the folder's file holds the approved revision at once, with no scan after it (fix
        // round after Task 9, D): the status says so once the publish that wrote the file has ended.
        assertTrue("holds", VoiceTests.waitUntil(30_000) { Holding.InFile in runBlocking { sync.status() }.holdings.values })
        runBlocking { model.refresh() }
        compose.waitUntil(30_000) { shows("Your folder's file holds this version.") }
    }

    // Spec 22.4.3: a file that another app or a PC adds to the context's folder waits for review on the screen.
    @Test
    fun aNewFileInTheFolderIsAChangeToReview() {
        show()
        compose.onNodeWithText(compose.activity.getString(R.string.customizations_choose_folder)).performClick()
        assertTrue("Ready", VoiceTests.waitUntil(30_000) { settings.value.state == FolderState.READY })
        folders.shell("mkdir -p ${ShellFolders.quoted("$path/instructions")} && echo 'Added by a PC.' > ${ShellFolders.quoted("$path/$PC")}")

        runBlocking { sync.sync() }
        runBlocking { model.refresh() }

        compose.waitUntil(30_000) { shows(compose.activity.getString(R.string.customizations_review, 1)) }
        compose.onNodeWithText(compose.activity.getString(R.string.customizations_review, 1)).performClick()
        compose.waitUntil(30_000) { shows("Changed in the folder, 1 file") }
    }

    private companion object {
        const val PATH = "instructions/kestrel-test-lamp.instructions.md"
        const val PC = "instructions/pc-kestrel-test.instructions.md"
    }
}
