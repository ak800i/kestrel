package dev.kestrel.app.customization

import androidx.room.Room
import androidx.room.testing.MigrationTestHelper
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.kestrel.agent.guidance.CustomizationContext
import dev.kestrel.agent.memory.Routine
import dev.kestrel.agent.memory.RoutineMatcher
import dev.kestrel.agent.memory.RoutineStep
import dev.kestrel.app.SettingKeys
import dev.kestrel.customization.conversion.ConversionState
import dev.kestrel.customization.conversion.ConvertedDomain
import dev.kestrel.customization.conversion.MemoryConversion
import dev.kestrel.customization.conversion.StoreCounts
import dev.kestrel.customization.guidance.StoreGuidance
import dev.kestrel.customization.learning.LearningScope
import dev.kestrel.customization.store.CustomizationRows
import dev.kestrel.customization.store.CustomizationStore
import dev.kestrel.customization.store.ItemKind
import dev.kestrel.customization.testing.testStore
import dev.kestrel.privacy.PrivacyStore
import dev.kestrel.privacy.crypto.AesGcmFieldCipher
import dev.kestrel.privacy.crypto.KeystoreErasableKey
import dev.kestrel.privacy.crypto.KeystoreKeys
import dev.kestrel.privacy.customizations.CustomizationArchiveStore
import dev.kestrel.privacy.db.KestrelDatabase
import dev.kestrel.privacy.settings.SettingsStore
import dev.kestrel.privacy.settings.StoredSetting
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID

/**
 * The conversion of 1.1.0's routines on the device with the real Keystore (spec 22.5.6 and 18.8; plan 8F, Task 10): from
 * 1.1.0's database (version 4) and from plan 8E's state (version 6, two markers set), each in a database file of the
 * test's own, the settings under the process's data key as 1.1.0 wrote them and a store key of the test's own, which it
 * erases. A "start" is the conversion that Kestrel's start runs. Nothing of the owner's database, store or keys is read or
 * written, and no routine's text is printed.
 */
@RunWith(AndroidJUnit4::class)
class RoutineConversionDeviceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val run = UUID.randomUUID().toString().take(8)
    private val name = "routine-conversion-test-$run.db"
    private val storeKey = "kestrel.test.routine-conversion.$run"
    private val cipher = AesGcmFieldCipher { KeystoreKeys.getOrCreate(KeystoreKeys.DATA_KEY) }
    private val opened = mutableListOf<KestrelDatabase>()

    @get:Rule
    val helper = MigrationTestHelper(instrumentation, KestrelDatabase::class.java)

    @After
    fun cleanUp() {
        opened.forEach { it.close() }
        context.deleteDatabase(name)
        KeystoreErasableKey.of(storeKey).erase()
    }

    private fun asset(path: String) = instrumentation.context.assets.open(path).use { it.readBytes() }

    // A settings row as 1.1.0's SettingsStore wrote it: the JSON under the data key, bound to settings/<name>.
    private fun SupportSQLiteDatabase.setting(key: String, json: ByteArray) {
        val payload = cipher.encrypt(json, "settings/$key".encodeToByteArray())
        execSQL("INSERT OR REPLACE INTO settings (name, payload) VALUES (?, ?)", arrayOf(key, payload))
    }

    // 1.1.0's two routine keys, in the forms that 1.1.0 stored.
    private fun SupportSQLiteDatabase.routines(routines: List<Routine>, signatures: Map<String, Int>) {
        setting("routines", Json.encodeToString(ListSerializer(Routine.serializer()), routines).encodeToByteArray())
        setting("routine-signatures", Json.encodeToString(MapSerializer(String.serializer(), Int.serializer()), signatures).encodeToByteArray())
    }

    // Kestrel's start on the test's database: Room migrates it to the current version, and the conversion's rows are its own.
    private fun open(): Pair<CustomizationRows, SettingsStore> {
        val database = KestrelDatabase.build(Room.databaseBuilder(context, KestrelDatabase::class.java, name))
        opened += database
        val settings = SettingsStore(database.settingsDao(), cipher)
        val archive = CustomizationArchiveStore(database.customizationDao(), PrivacyStore.transactionsOf(database), KeystoreErasableKey.of(storeKey), settings)
        return RoomCustomizationRows(archive) to settings
    }

    private fun store(rows: CustomizationRows) = testStore(CustomizationContext.Owner, rows, System::currentTimeMillis)

    private suspend fun start(rows: CustomizationRows) = MemoryConversion(rows, System::currentTimeMillis).run()

    // The routines that one command's guidance reads from its pin, as TaskRun matches them (spec 22.5.2).
    private suspend fun pinnedRoutines(store: CustomizationStore): List<Routine> {
        val pin = store.pin()
        try {
            return StoreGuidance(store, pin, LearningScope.OFF).routines().map { it.routine }
        } finally {
            store.commandEnded(pin)
        }
    }

    private suspend fun matched(store: CustomizationStore, request: String): String? =
        RoutineMatcher.match(request, pinnedRoutines(store), emptySet(), emptySet())?.routine?.name

    private suspend fun markers(settings: SettingsStore): List<ConvertedDomain> = (settings.read(SettingKeys.CUSTOMIZATION_CONVERTED) as StoredSetting.Value).value

    // Spec 22.5.6 and 18.8: from 1.1.0's database straight to this build, the facts, the route notes and the routines
    // convert, each routine into a private routine.json, and the converted routine matches through the command's pin.
    @Test
    fun from110sKeysTheThreeDomainsConvertAndTheRoutineMatches() = runBlocking {
        helper.createDatabase(name, 4).use { db ->
            db.setting("memory-facts", asset("memory-1.1.0/memory-facts.json"))
            db.setting("route-notes", asset("memory-1.1.0/route-notes.json"))
            db.routines(listOf(PLANTS, LIGHTS), mapOf("signature-a" to 2, "signature-b" to 1))
        }
        val (rows, settings) = open()

        val report = start(rows)

        assertEquals(listOf("facts", "route-notes", "routines"), report.converted.map { it.domain })
        val store = store(rows)
        val routines = store.view().items.filter { it.kind == ItemKind.ROUTINE }
        assertEquals(2, routines.size)
        assertTrue(routines.all { it.private })
        assertEquals(PLANTS.name, matched(store, "water the plants"))
        assertEquals(2 to 2, ConversionState.of(store).let { it.routines to it.signatures })
        assertEquals(setOf("facts", "route-notes", "routines"), markers(settings).map { it.domain }.toSet())
        assertEquals(StoredSetting.Absent, settings.read(LegacyKeys.ROUTINES))
        assertEquals(StoredSetting.Absent, settings.read(LegacyKeys.SIGNATURES))
    }

    // Spec 18.8: from plan 8E's state (its two markers set, the routine keys there), only the routines convert, and the
    // two markers keep their counts.
    @Test
    fun fromPlan8EsStateOnlyTheRoutinesConvert() = runBlocking {
        val earlier = listOf(ConvertedDomain("facts", mapOf("facts" to 3, "aliases" to 0)), ConvertedDomain("route-notes", mapOf("notes" to 0)))
        helper.createDatabase(name, 6).use { db ->
            db.setting(SettingKeys.CUSTOMIZATION_CONVERTED.name, Json.encodeToString(ListSerializer(ConvertedDomain.serializer()), earlier).encodeToByteArray())
            db.routines(listOf(PLANTS), mapOf("signature-a" to 2))
        }
        val (rows, settings) = open()

        val report = start(rows)

        assertEquals(listOf("routines"), report.converted.map { it.domain })
        assertEquals(earlier + ConvertedDomain("routines", mapOf("routines" to 1, "signatures" to 1)), markers(settings))
        val store = store(rows)
        assertEquals(StoreCounts(factsEntries = 0, convertedNotes = 0, waiting = 0, convertedItems = 1, routines = 1, signatures = 1), ConversionState.of(store))
        assertEquals(PLANTS.name, matched(store, "water the plants"))
        assertEquals(StoredSetting.Absent, settings.read(LegacyKeys.ROUTINES))
    }

    // Spec 22.5.6: a second start after the routines' conversion changes nothing.
    @Test
    fun aSecondStartChangesNothing() = runBlocking {
        helper.createDatabase(name, 6).use { db -> db.routines(listOf(PLANTS, LIGHTS), mapOf("signature-a" to 2)) }
        val (rows, settings) = open()
        start(rows)
        val store = store(rows)
        val before = Triple(store.view().items.map { it.id to it.approved }, ConversionState.of(store), markers(settings))

        assertEquals(emptyList<ConvertedDomain>(), start(rows).converted)
        assertEquals(before, Triple(store.view().items.map { it.id to it.approved }, ConversionState.of(store), markers(settings)))
    }

    // Spec 22.5.6: 300 routines and one of more than 256 KB, beyond every folder limit, are kept whole and match; "Delete
    // all customizations" followed by two starts brings none of them back.
    @Test
    fun threeHundredRoutinesAndAHugeOneAreKeptAndMatchAndDeleteAllBringsNothingBack() = runBlocking {
        val many = FIRST.flatMap { first -> SECOND.map { second -> "$first $second" } }.take(300).mapIndexed { index, words ->
            Routine("Kestrel routine $words", listOf("kestrel routine $words"), emptyList(), listOf(RoutineStep("back")), index.toLong())
        }
        val huge = Routine("Kestrel huge routine", listOf("kestrel huge routine"), emptyList(), listOf(RoutineStep("type_text", text = "x".repeat(300_000))), 1_000)
        helper.createDatabase(name, 6).use { db -> db.routines(many + huge, emptyMap()) }
        val (rows, settings) = open()

        start(rows)

        val store = store(rows)
        assertEquals(301, store.view().items.count { it.kind == ItemKind.ROUTINE })
        assertTrue(store.approvedFiles().any { it.path.endsWith("/routine.json") && it.bytes.size > 256 * 1024 })
        assertEquals(huge.name, matched(store, "kestrel huge routine"))
        assertEquals(many[150].name, matched(store, many[150].phrasings.single()))

        assertTrue(store.deleteAll())
        start(rows)
        start(rows)

        assertTrue(store.view().items.isEmpty())
        assertEquals(StoreCounts(0, 0, 0, 0, 0, 0), ConversionState.of(store))
        assertEquals(null, matched(store, "kestrel huge routine"))
        assertTrue(markers(settings).any { it.domain == "routines" })
    }

    private companion object {
        val PLANTS = Routine("Plants", listOf("water the plants", "plants please", "the plants now"), emptyList(), listOf(RoutineStep("back")), 1)
        val LIGHTS = Routine("Lights", listOf("dim the lights", "lights low", "the lights now"), emptyList(), listOf(RoutineStep("back")), 2)

        // Words far apart, so that no two of the 300 phrasings match one request.
        val FIRST = listOf(
            "amber", "bridge", "cactus", "dolphin", "engine", "forest", "guitar", "harbor", "island", "jungle",
            "kettle", "lantern", "meadow", "needle", "orchid", "pepper", "quartz", "rocket", "saddle", "tunnel",
        )
        val SECOND = listOf("violet", "window", "yellow", "zebra", "anchor", "basket", "candle", "desert", "falcon", "garden", "helmet", "jacket", "ladder", "mirror", "napkin")
    }
}
