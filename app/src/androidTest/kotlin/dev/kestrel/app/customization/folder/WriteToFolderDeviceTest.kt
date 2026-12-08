package dev.kestrel.app.customization.folder

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.kestrel.agent.guidance.CustomizationContext
import dev.kestrel.agent.memory.Routine
import dev.kestrel.agent.memory.RoutineStep
import dev.kestrel.app.KestrelApplication
import dev.kestrel.app.conversation.ComposerHandoff
import dev.kestrel.app.customization.LearningSwitch
import dev.kestrel.app.customization.LegacyKeys
import dev.kestrel.app.customization.RoomCustomizationRows
import dev.kestrel.app.customization.SkillDrafter
import dev.kestrel.app.customization.screen.CustomizationNote
import dev.kestrel.app.customization.screen.CustomizationsLog
import dev.kestrel.app.customization.screen.CustomizationsModel
import dev.kestrel.app.customization.transfer.ShareCache
import dev.kestrel.app.debug.EvaluationSessions
import dev.kestrel.app.debug.OwnerFolderPrecondition
import dev.kestrel.app.debug.ShellFolders
import dev.kestrel.app.voice.VoiceTests
import dev.kestrel.customization.conversion.LegacyFact
import dev.kestrel.customization.conversion.MemoryConversion
import dev.kestrel.customization.folder.FolderChoice
import dev.kestrel.customization.folder.FolderState
import dev.kestrel.customization.folder.FolderSync
import dev.kestrel.customization.format.Layout
import dev.kestrel.customization.learning.SuggestionDesk
import dev.kestrel.customization.store.CustomizationStore
import dev.kestrel.customization.store.ItemKind
import dev.kestrel.customization.store.publishable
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
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.security.SecureRandom

/**
 * "Write to the folder…" on kestrel-api37 (main spec 22.5.6 and 22.6.4; plan 8F, Task 8), in an evaluation context of the
 * test's own, as plan 8D's folder tests run: its own in-memory database and keys, whose settings hold 1.1.0's facts and
 * routines for the conversion, its own folder record, and a test folder that the test made and picked with the picker's
 * taps ([TestFolders]). Nothing of the owner's is chosen, changed or restored.
 */
@RunWith(AndroidJUnit4::class)
class WriteToFolderDeviceTest {
    @get:Rule
    val noOwnerFolder = NoOwnerFolder()

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val graph = (context.applicationContext as KestrelApplication).graph
    private val folders = TestFolders(context)
    private val alias = "kestrel.test.write-to-folder.${System.nanoTime()}"
    private val settingsAlias = "$alias.settings"
    private val database = Room.inMemoryDatabaseBuilder(context, KestrelDatabase::class.java).build()
    private val legacy = SettingsStore(database.settingsDao(), AesGcmFieldCipher { KeystoreErasableKey.of(settingsAlias).get() })
    private val rows = RoomCustomizationRows(CustomizationArchiveStore(database.customizationDao(), PrivacyStore.transactionsOf(database), KeystoreErasableKey.of(alias), legacy))
    private val store = testStore(CustomizationContext.Evaluation(EvaluationSessions.newId()), rows, System::currentTimeMillis)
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
    private val shareFolder = File(context.cacheDir, "test-write-to-folder-shares-${System.nanoTime()}")
    private val log = object : CustomizationsLog {
        override fun failure(error: Throwable) = Unit

        override fun note(note: CustomizationNote) = Unit
    }
    private val model = CustomizationsModel(store, SuggestionDesk(store), SkillDrafter { null }, LearningSwitch(legacy), ShareCache(shareFolder, System::currentTimeMillis, scope), log, folder, ComposerHandoff())
    private var path = ""

    @Before
    fun startClean() {
        folders.start()
        path = folders.make()
    }

    // The test's sync work stops first and is joined, then the lease's end releases the test folder's grant through its
    // checked path and deletes the folder.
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

    private fun holds(file: String, text: String): Boolean = folders.shell("cat ${ShellFolders.quoted("$path/$file")} 2>/dev/null").contains(text)

    // Spec 22.5.6 and 22.6.4: a converted facts item and a converted routine that the owner switched on are in the folder
    // after the sync, as a memory file and as routine.json; a routine that he left off is not.
    @Test
    fun theSwitchedItemsAreInTheFolderAfterTheSyncAndAnItemLeftOffIsNot() {
        runBlocking {
            legacy.set(LegacyKeys.FACTS, listOf(LegacyFact("kestrel test colour", "blue")))
            legacy.set(LegacyKeys.ROUTINES, listOf(routine("Kestrel test lamp")))
            MemoryConversion(rows, System::currentTimeMillis).run()
            store.skills.saveRoutine(routine("Kestrel test fan"))
        }
        folders.pick(path) { pick -> model.chooseFolder(pick) }
        assertTrue("Ready", VoiceTests.waitUntil(30_000) { settings.value.state == FolderState.READY })
        val routines = runBlocking { store.publishable() }.filter { it.kind == ItemKind.ROUTINE }.associate { it.path.substringAfter(Layout.SKILLS).substringBefore('/') to it }
        val lamp = routines.getValue("kestrel-test-lamp")
        val fan = routines.getValue("kestrel-test-fan")

        runBlocking {
            model.writeToFolder.open()
            val facts = model.state.value.writing!!.items.single { it.kind == ItemKind.FACTS }
            model.writeToFolder.switch(facts.item, on = true)
            model.writeToFolder.switch(lamp.item, on = true)
            model.writeToFolder.write()
            sync.sync()
        }

        assertTrue("facts", VoiceTests.waitUntil(30_000) { holds(Layout.OWNER_MEMORY, "- kestrel test colour = blue") })
        assertTrue("routine", VoiceTests.waitUntil(30_000) { holds(lamp.path, "\"Kestrel test lamp\"") })
        assertEquals("", folders.shell("ls ${ShellFolders.quoted("$path/${fan.path}")} 2>/dev/null").trim())
        assertTrue("the routine left off stays private", runBlocking { store.publishable() }.any { it.item == fan.item })
    }

    private fun routine(name: String) = Routine(name, listOf(name.lowercase()), emptyList(), listOf(RoutineStep("back")), 1L)
}
