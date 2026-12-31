package dev.kestrel.app.customization

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.kestrel.agent.guidance.CustomizationContext
import dev.kestrel.agent.guidance.DraftStaging
import dev.kestrel.agent.guidance.RunCourse
import dev.kestrel.agent.guidance.RunUse
import dev.kestrel.agent.memory.Recording
import dev.kestrel.agent.memory.Routine
import dev.kestrel.agent.memory.RoutineStep
import dev.kestrel.agent.memory.SkillDraft
import dev.kestrel.agent.memory.SkillDrafts
import dev.kestrel.agent.observe.Quoting
import dev.kestrel.customization.format.RoutineFormat
import dev.kestrel.customization.learning.LearningOperations
import dev.kestrel.customization.learning.LearningScope
import dev.kestrel.customization.learning.PutBack
import dev.kestrel.customization.learning.SuggestionDesk
import dev.kestrel.customization.learning.UseLedger
import dev.kestrel.customization.routes.RouteLines
import dev.kestrel.customization.store.ChangeResult
import dev.kestrel.customization.store.CustomizationStore
import dev.kestrel.customization.store.DueFolder
import dev.kestrel.customization.store.EntryUsage
import dev.kestrel.customization.store.ItemUsage
import dev.kestrel.customization.store.LineOrigin
import dev.kestrel.customization.store.LineSeed
import dev.kestrel.customization.store.Origin
import dev.kestrel.customization.store.OwnEdit
import dev.kestrel.customization.store.Privacy
import dev.kestrel.customization.store.Provenance
import dev.kestrel.customization.store.RemovalKind
import dev.kestrel.customization.store.UsageRow
import dev.kestrel.customization.store.UseRows
import dev.kestrel.customization.store.UseStamp
import dev.kestrel.customization.testing.testStore
import dev.kestrel.privacy.PrivacyStore
import dev.kestrel.privacy.crypto.AesGcmFieldCipher
import dev.kestrel.privacy.crypto.KeystoreErasableKey
import dev.kestrel.privacy.customizations.CustomizationArchiveStore
import dev.kestrel.privacy.db.KestrelDatabase
import dev.kestrel.privacy.settings.SettingsStore
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID

/**
 * The learning loop's store on the device with the real Keystore (spec 22.8.2 and 22.8.3, 18.8's row of 8H; plan 8H,
 * Task 12): the usage rows, expiry, the removal of a skill folder and "Put back", in a database file of the test's own,
 * with a store key and a settings key of its own, which it erases, and the store's clock injected. Nothing of the owner's
 * database, store or keys is read or written, and the texts are made up.
 */
@RunWith(AndroidJUnit4::class)
class LearningStoreDeviceTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val run = UUID.randomUUID().toString().take(8)
    private val name = "learning-store-test-$run.db"
    private val storeKey = "kestrel.test.learning-store.$run"
    private val settingsKey = "$storeKey.settings"
    private val database = KestrelDatabase.build(Room.databaseBuilder(context, KestrelDatabase::class.java, name))
    private val rows = RoomCustomizationRows(
        CustomizationArchiveStore(
            database.customizationDao(),
            PrivacyStore.transactionsOf(database),
            KeystoreErasableKey.of(storeKey),
            SettingsStore(database.settingsDao(), AesGcmFieldCipher { KeystoreErasableKey.of(settingsKey).get() }),
        ),
    )
    private var now = START
    private val store = testStore(CustomizationContext.Owner, rows, { now })
    private val ledger = UseLedger(store, LearningScope.FULL)
    private val operations = LearningOperations(store)

    @After
    fun cleanUp() {
        database.close()
        context.deleteDatabase(name)
        KeystoreErasableKey.of(storeKey).erase()
        KeystoreErasableKey.of(settingsKey).erase()
    }

    @Test
    fun savingARoutineBeforeDraftItUsesNoModel() = runBlocking {
        val desk = SuggestionDesk(store)
        val steps = listOf(RoutineStep("back"))
        val recording = Recording("Do photos", steps, "photo.task")
        val offer = desk.offerSkill("photo.task", recording, null)!!
        store.skills.saveRoutine(Routine("photos", listOf("do photos"), emptyList(), steps, now))
        var choices = 0
        val drafting = SkillDrafting(
            SkillDrafts(this, { error("No call to log") }, {}) { _, error -> throw error },
            desk, store.skills.routineWrites, { null }, { choices++; null }, { Quoting.OFF }, { now },
        )

        val result = drafting.draft(offer.id)

        assertEquals(0, choices)
        assertEquals(DraftStaging.Gone, result)
        assertNull(desk.offerSkill("photo.task", recording, null))
        assertTrue(desk.pending().isEmpty())
    }

    @Test
    fun stopInsideStagingRollsBackBothFilesAndKeepsTheOffer() = runBlocking {
        var staging: Job? = null
        val local = testStore(CustomizationContext.Owner, rows, { now }, newId = {
            staging?.cancel()
            UUID.randomUUID().toString()
        })
        val desk = SuggestionDesk(local)
        val steps = listOf(RoutineStep("back"))
        val recording = Recording("Do photos", steps, "photo.task")
        val offer = desk.offerSkill("photo.task", recording, null)!!
        val routine = Routine("photos", listOf("do photos"), emptyList(), steps, now)
        val draft = SkillDraft("Photos", "Show photos.", "Open photos.", routine, "photo.task")

        val job = launch {
            // The first new candidate ID is allocated inside the transaction, after removing the offer.
            staging = coroutineContext[Job]
            desk.stageDraft(offer.id, draft)
        }
        job.join()

        assertTrue(job.isCancelled)
        assertEquals(0, local.view().pending.size)
        assertEquals(listOf(offer.id), desk.pending().map { it.id })
    }

    // Behaviour 1 (spec 22.8.3; plan 8H, "Reading the owner's existing rows" and decision 10): a route line's row as an 8E
    // build stored it, its failed runs as `failedRuns` and no uses or stamp, reads with no uses and no stamp and keeps its
    // counts; the first record, of any course, stamps it with now and the count of verified tasks.
    @Test
    fun aRouteLinesRowInPlan8EsFormReadsWithNoUsesAndNoStampAndTheFirstRecordStampsIt() = runBlocking {
        val app = store.save(OwnEdit(null, TELEGRAM, app(ROUTE_CHATS), null)) as ChangeResult.Done
        val plan8E = """{"item":"${app.item}","line":"${UseRows.lineFingerprint(ROUTE_CHATS)}","provenance":"learned","proposals":1,"failedRuns":2,"converted":[]}"""
        rows.write { tables ->
            tables.putUsage(UsageRow(ROUTE_ROW, plan8E.encodeToByteArray()))
            repeat(3) { UseRows.countVerified(tables) }
        }

        val read = entry(ROUTE_ROW)!!
        assertEquals(listOf(Provenance.LEARNED, 1, 2, 0), listOf(read.provenance, read.proposals, read.failedRuns, read.uses))
        assertNull(read.since)
        now = START + DAY

        ledger.record(use(RunCourse.OUTSIDE))

        val stamped = entry(ROUTE_ROW)!!
        assertEquals(listOf(START + DAY, 3L), stamp(stamped.since))
        assertEquals(listOf(Provenance.LEARNED, 1, 2, 0), listOf(stamped.provenance, stamped.proposals, stamped.failedRuns, stamped.uses))
    }

    // Behaviour 2 (spec 22.8.2): a learned memory entry stays through 19 verified records 60 days after its stamp; the 20th
    // removes it by Kestrel's revision of its file and lists its removal, and "Put back" writes it again, learned and
    // stamped now.
    @Test
    fun aLearnedEntryExpiresAtSixtyDaysAndTwentyVerifiedTasksAndPutBackWritesItAgain() = runBlocking {
        val memory = store.commitKestrel(
            OwnEdit(null, MEMORY, "- tea\n- milk\n", null),
            Privacy.PRIVATE,
            LineOrigin.ByLine(Provenance.OWNER, mapOf("- milk" to LineSeed(Provenance.LEARNED))),
        ) as ChangeResult.Done
        assertEquals(listOf(START, 0L), stamp(line(memory.item, "- milk")!!.since))
        now = START + 60 * DAY

        repeat(19) { ledger.record(use(RunCourse.VERIFIED)) }

        assertEquals("- tea\n- milk\n", store.itemDetail(memory.item)!!.text)

        ledger.record(use(RunCourse.VERIFIED))

        val expired = store.itemDetail(memory.item)!!
        assertEquals("- tea\n", expired.text)
        assertEquals(Origin.Kestrel, expired.approved!!.origin)
        assertNull(line(memory.item, "- milk"))
        val removal = operations.view().removals.single()
        assertEquals(listOf(RemovalKind.ENTRY, MEMORY, "- milk"), listOf(removal.kind, removal.path, removal.text))
        now += DAY

        assertEquals(PutBack.Done, operations.putBack(removal.id))

        assertEquals("- tea\n- milk\n", store.itemDetail(memory.item)!!.text)
        val back = line(memory.item, "- milk")!!
        assertEquals(Provenance.LEARNED, back.provenance)
        assertEquals(listOf(now, 20L), stamp(back.since))
        assertTrue(operations.view().removals.isEmpty())
    }

    // Behaviour 3 (spec 22.8.2; plan 8H, decision 18): a learned skill folder whose members are both due is marked by a
    // verified record, which removes nothing; removeDue removes it and lists it, and "Put back" makes its files again at
    // their paths, private, with their bytes.
    @Test
    fun aLearnedSkillFolderIsMarkedRemovedByRemoveDueAndPutBackPrivate() = runBlocking {
        val files = listOf(PHOTOS to skill(), PHOTOS_ROUTINE to routine())
        val made = files.map { (path, text) ->
            store.commitKestrel(OwnEdit(null, path, text, null), Privacy.PRIVATE, LineOrigin.All(Provenance.LEARNED)) as ChangeResult.Done
        }
        rows.write { tables -> made.forEachIndexed { index, done -> UseRows.putItem(tables, "skill-usage-$index", ItemUsage(done.item, Provenance.LEARNED, since = UseStamp(START, 0))) } }
        now = START + 60 * DAY
        rows.write { tables -> repeat(19) { UseRows.countVerified(tables) } }

        ledger.record(use(RunCourse.VERIFIED))

        val due = operations.dueFolders()
        assertEquals(listOf(DueFolder("photos", made.associate { it.item to it.revision })), due)
        assertEquals(2, photos())

        assertTrue(operations.removeDue(due.single(), emptyMap()))

        assertEquals(0, photos())
        assertEquals(emptyList<DueFolder>(), operations.dueFolders())
        val removal = operations.view().removals.single()
        assertEquals(listOf(RemovalKind.SKILL, "photos"), listOf(removal.kind, removal.text))
        now += DAY

        assertEquals(PutBack.Done, operations.putBack(removal.id))

        val back = store.view().items.filter { it.path.startsWith(PHOTOS_FOLDER) }.sortedBy { it.path }
        assertEquals(files.map { it.first }.sorted(), back.map { it.path })
        for (item in back) {
            val detail = store.itemDetail(item.id)!!
            assertTrue(detail.approved!!.private)
            assertEquals(files.toMap()[item.path], detail.text)
        }
        val usages = rows.read { tables -> back.map { UseRows.itemRow(tables, it.id)!!.second } }
        assertEquals(listOf(Provenance.LEARNED, Provenance.LEARNED), usages.map { it.provenance })
        assertFalse(operations.view().removals.any { it.id == removal.id })
    }

    private suspend fun entry(id: String): EntryUsage? = rows.read { UseRows.entries(it)[id] }

    private suspend fun line(item: String, line: String): EntryUsage? =
        rows.read { UseRows.entries(it) }.values.singleOrNull { it.item == item && it.line == UseRows.lineFingerprint(line) }

    private suspend fun photos(): Int = store.view().items.count { it.path.startsWith(PHOTOS_FOLDER) }

    private fun stamp(stamp: UseStamp?): List<Long>? = stamp?.let { listOf(it.time, it.tasks) }

    private fun use(course: RunCourse) = RunUse(course, emptyList(), emptyList(), emptyList(), emptySet(), null)

    private fun app(vararg routes: String) =
        "---\napplyTo: 'app:$TELEGRAM_APP'\n---\nUse the search.\n${RouteLines.HEADING}\n${routes.joinToString("") { "$it\n" }}"

    private fun skill() = "---\nname: photos\ndescription: The photos skill.\n---\nSteps.\n"

    private fun routine() = RoutineFormat.write(Routine("photos", listOf("do photos"), emptyList(), listOf(RoutineStep("back")), 1L)).decodeToString()

    private companion object {
        const val DAY = 24L * 60 * 60 * 1000
        const val START = 1_800_000_000_000L
        const val MEMORY = "memory/owner.md"
        const val PHOTOS_FOLDER = "skills/photos/"
        const val PHOTOS = "skills/photos/SKILL.md"
        const val PHOTOS_ROUTINE = "skills/photos/routine.json"
        const val TELEGRAM_APP = "org.telegram.messenger"
        val TELEGRAM = RouteLines.path(TELEGRAM_APP)
        const val ROUTE_CHATS = "- open \"Chats\" → tap \"New chat\""
        const val ROUTE_ROW = "route-line-of-plan-8e"
    }
}
