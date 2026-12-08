package dev.kestrel.app.customization

import androidx.room.Room
import androidx.room.testing.MigrationTestHelper
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.kestrel.agent.guidance.CustomizationContext
import dev.kestrel.agent.guidance.MemoryEntry
import dev.kestrel.app.SettingKeys
import dev.kestrel.app.debug.CustomizationHookAnswers
import dev.kestrel.app.debug.OwnerDiagnostics
import dev.kestrel.app.debug.OwnerFolderEvidence
import dev.kestrel.customization.conversion.ConversionDomain
import dev.kestrel.customization.conversion.ConversionState
import dev.kestrel.customization.conversion.ConvertedDomain
import dev.kestrel.customization.conversion.LegacyMemory
import dev.kestrel.customization.conversion.MemoryConversion
import dev.kestrel.customization.conversion.StoreCounts
import dev.kestrel.customization.store.CustomizationRows
import dev.kestrel.customization.store.CustomizationStore
import dev.kestrel.customization.store.CustomizationTables
import dev.kestrel.customization.store.OwnEdit
import dev.kestrel.customization.testing.testStore
import dev.kestrel.privacy.PrivacyStore
import dev.kestrel.privacy.crypto.AesGcmFieldCipher
import dev.kestrel.privacy.crypto.KeystoreErasableKey
import dev.kestrel.privacy.crypto.KeystoreKeys
import dev.kestrel.privacy.customizations.CustomizationArchiveStore
import dev.kestrel.privacy.db.KestrelDatabase
import dev.kestrel.privacy.db.SettingRow
import dev.kestrel.privacy.settings.SettingsStore
import dev.kestrel.privacy.settings.StoredSetting
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.put
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID

/**
 * The conversion of 1.1.0's memory on the device with the real Keystore (spec 22.5.6; plan 8E): from 1.1.0's database
 * (version 4) and from 8C's and 8D's (version 6 with the old keys), each in a database file of the test's own, under the
 * process's data key for the settings, as 1.1.0 wrote them, and a store key of the test's own, which it erases. Nothing
 * of the owner's database, store or keys is read or written.
 */
@RunWith(AndroidJUnit4::class)
class MemoryConversionDeviceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val run = UUID.randomUUID().toString().take(8)
    private val name = "conversion-test-$run.db"
    private val storeKey = "kestrel.test.conversion.$run"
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

    // The test APK's own assets (review): the fixtures live in androidTest, never in the app.
    private fun asset(path: String) = instrumentation.context.assets.open(path).use { it.readBytes() }

    // A settings row as 1.1.0's SettingsStore wrote it: the JSON under the data key, bound to settings/<name>.
    private fun SupportSQLiteDatabase.setting(key: String, json: ByteArray) {
        val payload = cipher.encrypt(json, "settings/$key".encodeToByteArray())
        execSQL("INSERT OR REPLACE INTO settings (name, payload) VALUES (?, ?)", arrayOf(key, payload))
    }

    // Kestrel's start on the test's database: Room migrates it to the current version, and the conversion's rows are its own.
    private fun open(): Triple<CustomizationRows, SettingsStore, KestrelDatabase> {
        val database = KestrelDatabase.build(Room.databaseBuilder(context, KestrelDatabase::class.java, name))
        opened += database
        val settings = SettingsStore(database.settingsDao(), cipher)
        val archive = CustomizationArchiveStore(database.customizationDao(), PrivacyStore.transactionsOf(database), KeystoreErasableKey.of(storeKey), settings)
        return Triple(RoomCustomizationRows(archive), settings, database)
    }

    private fun store(rows: CustomizationRows) = testStore(CustomizationContext.Owner, rows, System::currentTimeMillis)

    // 1.1.0's facts with 5,000 aliases and a fact of more than 1,000 characters added, as JSON that kotlinx writes whole.
    private fun manyFacts(): ByteArray {
        val facts = Json.parseToJsonElement(asset("memory-1.1.0/memory-facts.json").decodeToString()).jsonArray
        val long = buildJsonObject {
            put("key", "the \"long\" = → note")
            put("value", "x".repeat(1_200) + "\nsecond = line → \"quoted\"")
            put("kind", "FACT")
            put("created", JsonPrimitive(1764000000010))
        }
        val aliases = (1..5_000).map { n ->
            buildJsonObject {
                put("key", "alias $n")
                put("value", "contact Person $n")
                put("kind", "ALIAS")
                put("created", JsonPrimitive(n.toLong()))
            }
        }
        return JsonArray(facts + long + aliases).toString().encodeToByteArray()
    }

    // Spec 22.5.6: from 1.1.0's database straight to this build: 5,000 aliases, a fact of more than 1,000 characters, and
    // two notes of one route, which become one line that keeps both whole.
    @Test
    fun from110sDatabaseTheMemoryConvertsAndWorks() = runBlocking {
        helper.createDatabase(name, 4).use { db ->
            db.setting("memory-facts", manyFacts())
            db.setting("route-notes", asset("memory-1.1.0/route-notes.json"))
        }
        val (rows, settings) = open()

        val report = MemoryConversion(rows, System::currentTimeMillis).run()

        assertEquals(emptyList<ConversionDomain>(), report.unreadable)
        val store = store(rows)
        val entries = store.memory().single().entries
        assertEquals(5_004, entries.size)
        assertTrue(MemoryEntry.Fact("the \"long\" = → note", "x".repeat(1_200) + "\nsecond = line → \"quoted\"") in entries)
        assertTrue(MemoryEntry.Fact("long \"one\" = → key", "first line\nsecond = line → \"quoted\" and more") in entries)
        assertEquals(StoreCounts(factsEntries = 5_004, convertedNotes = 2, waiting = 1, convertedItems = 2, routines = 0, signatures = 0), ConversionState.of(store))
        assertEquals(StoredSetting.Absent, settings.read(LegacyKeys.FACTS))
        assertEquals(StoredSetting.Absent, settings.read(LegacyKeys.ROUTE_NOTES))
        assertEquals(setOf("facts", "route-notes", "routines"), settings.get(SettingKeys.CUSTOMIZATION_CONVERTED).map { it.domain }.toSet())
        val file = store.view().items.first { it.path == "instructions/apps/dev.kestrel.testapp.instructions.md" }
        assertTrue(store.itemDetail(file.id)!!.text!!.contains("- open \"Chats\" → tap \"Saved Messages\" (version 1.1, en-US)\n"))
        assertTrue(file.private)
        val usage = ConversionState.usages(store).single()
        assertEquals(5 to 1, usage.proposals to usage.failedRuns)
    }

    // Spec 22.5.6 (review): from 8C's or 8D's build (version 6, the old keys still there), with an app file that holds a
    // route already, which takes the note whole and turns private, and an app file that Kestrel cannot use, which takes nothing.
    @Test
    fun fromAVersion6DatabaseTheMemoryMergesWithTheFilesThatAreThere() = runBlocking {
        val notes = """{"dev.kestrel.testapp":[{"packageName":"dev.kestrel.testapp","path":"tap \"Chats\"","version":"1.0","language":"en-US","proposals":2,"strikes":1,"created":1}],""" +
            """"org.example.broken":[{"packageName":"org.example.broken","path":"tap \"Go\"","version":"2","language":"en-US","proposals":3,"strikes":0,"created":2}]}"""
        helper.createDatabase(name, 6).use { db ->
            db.setting("memory-facts", asset("memory-1.1.0/memory-facts.json"))
            db.setting("route-notes", notes.encodeToByteArray())
        }
        val (rows, settings) = open()
        val store = store(rows)
        val own = "---\napplyTo: 'app:dev.kestrel.testapp'\n---\n## Routes\n- tap \"Chats\"\n"
        val broken = "---\napplyTo: 'planet:mars'\n---\nMine.\n"
        store.save(OwnEdit(null, "instructions/apps/dev.kestrel.testapp.instructions.md", own, null))
        store.save(OwnEdit(null, "instructions/apps/org.example.broken.instructions.md", broken, null))

        val converted = MemoryConversion(rows, System::currentTimeMillis).run().converted.first { it.domain == "route-notes" }

        assertEquals(mapOf("notes" to 2, "lines" to 0, "merged" to 1, "waiting" to 1, "apps" to 1, "unusable" to 1), converted.counts)
        val texts = store.view().items.associate { it.path to (store.itemDetail(it.id)!!.text to it.private) }
        assertEquals(own to true, texts.getValue("instructions/apps/dev.kestrel.testapp.instructions.md"))
        assertEquals(broken to false, texts.getValue("instructions/apps/org.example.broken.instructions.md"))
        assertEquals(StoreCounts(factsEntries = 3, convertedNotes = 1, waiting = 1, convertedItems = 2, routines = 0, signatures = 0), ConversionState.of(store))
        assertEquals(StoredSetting.Absent, settings.read(LegacyKeys.FACTS))
    }

    // Spec 22.5.6 (review): a key that fails its check is not converted, is kept byte for byte, and gets no marker; the
    // other domains convert (the routines' with nothing to move, plan 8F).
    @Test
    fun aKeyThatFailsItsCheckIsKeptAndNotConverted() = runBlocking {
        helper.createDatabase(name, 6).use { db ->
            db.setting("memory-facts", asset("memory-1.1.0/memory-facts.json"))
            db.setting("route-notes", asset("memory-1.1.0/route-notes.json"))
        }
        val (rows, settings, database) = open()
        val damaged = database.settingsDao().getNow("memory-facts")!!.payload.copyOf().also { it[it.lastIndex] = (it[it.lastIndex] + 1).toByte() }
        database.settingsDao().putNow(SettingRow("memory-facts", damaged))

        val report = MemoryConversion(rows, System::currentTimeMillis).run()

        assertEquals(listOf(ConversionDomain.FACTS), report.unreadable)
        assertArrayEquals(damaged, database.settingsDao().getNow("memory-facts")!!.payload)
        assertEquals(listOf("route-notes", "routines"), settings.get(SettingKeys.CUSTOMIZATION_CONVERTED).map { it.domain })
        assertTrue(store(rows).memory().isEmpty())
    }

    // Review rounds 2 and 3: the debug diagnostics, owner-check's hashes (its memory, safety and folder parts) and
    // conversion-state, read a damaged state strictly: a facts key, a route-notes key, a marker, the safety settings and
    // the folder's setting that fail their check are named unreadable (the folder's evidence incomplete) and stay byte
    // for byte, where SettingsStore.get would delete them.
    @Test
    fun theDiagnosticsLeaveADamagedStateByteForByte() = runBlocking {
        val safety = listOf(SettingKeys.SAFETY, SettingKeys.AGENT_FREE_APPS, SettingKeys.ADVANCED)
        val names = listOf("memory-facts", "route-notes", SettingKeys.CUSTOMIZATION_CONVERTED.name, SettingKeys.CUSTOMIZATION_FOLDER.name) + safety.map { it.name }
        helper.createDatabase(name, 6).use { db ->
            db.setting("memory-facts", asset("memory-1.1.0/memory-facts.json"))
            db.setting("route-notes", asset("memory-1.1.0/route-notes.json"))
            // Any bytes do: each row is damaged below, so that its check fails whatever it held.
            (names - listOf("memory-facts", "route-notes")).forEach { db.setting(it, "{}".encodeToByteArray()) }
        }
        val (rows, settings, database) = open()
        val dao = database.settingsDao()
        val damaged = names.associateWith { key ->
            val row = dao.getNow(key)!!
            row.payload.copyOf().also { it[it.lastIndex] = (it[it.lastIndex] + 1).toByte() }.also { dao.putNow(SettingRow(key, it)) }
        }

        val state = OwnerDiagnostics.conversionState(store(rows), settings)
        val hashed = (listOf(LegacyKeys.FACTS, LegacyKeys.ROUTE_NOTES, SettingKeys.CUSTOMIZATION_CONVERTED) + safety).map { OwnerDiagnostics.encoded(settings, it) }
        val folder = OwnerFolderEvidence.read(settings) { OwnerFolderEvidence.of(it, context.contentResolver) }

        assertEquals("converted=unreadable read=0,0,0,0,0,0,0,0,0,0 store=0,0,0,0,0,0 legacy=unreadable,unreadable,unreadable,0,0 canaries=0", state)
        assertTrue(hashed.all { it.endsWith("=" + CustomizationHookAnswers.UNREADABLE) })
        assertFalse(folder.complete)
        assertNull(folder.lines())
        damaged.forEach { (key, bytes) -> assertArrayEquals(key, bytes, dao.getNow(key)!!.payload) }
    }

    // Spec 22.5.6: a second start after a conversion changes nothing.
    @Test
    fun aSecondStartChangesNothing() = runBlocking {
        helper.createDatabase(name, 6).use { db -> db.setting("memory-facts", asset("memory-1.1.0/memory-facts.json")) }
        val (rows) = open()
        MemoryConversion(rows, System::currentTimeMillis).run()
        val before = store(rows).view()

        assertEquals(emptyList<ConvertedDomain>(), MemoryConversion(rows, System::currentTimeMillis).run().converted)
        assertEquals(before.items.map { it.id to it.approved }, store(rows).view().items.map { it.id to it.approved })
    }

    // Spec 22.5.6: a process ended inside the conversion leaves the old state, and the next start converts.
    @Test
    fun aConversionEndedInsideItsTransactionLeavesTheOldStateAndTheNextStartConverts() = runBlocking {
        helper.createDatabase(name, 6).use { db -> db.setting("memory-facts", asset("memory-1.1.0/memory-facts.json")) }
        val (rows, settings) = open()
        val ending = object : CustomizationRows by rows {
            override suspend fun <T> converting(block: (CustomizationTables, LegacyMemory) -> T): T = rows.converting { tables, legacy ->
                block(
                    tables,
                    object : LegacyMemory by legacy {
                        override fun markConverted(domain: ConvertedDomain) = error("the process ended")
                    },
                )
            }
        }

        assertEquals(ConversionDomain.entries, MemoryConversion(ending, System::currentTimeMillis).run().failed.map { it.domain })
        assertEquals(3, (settings.read(LegacyKeys.FACTS) as StoredSetting.Value).value.size)
        assertTrue(store(rows).view().items.isEmpty())
        assertNull(settings.get(SettingKeys.CUSTOMIZATION_CONVERTED).firstOrNull())

        MemoryConversion(rows, System::currentTimeMillis).run()
        assertEquals(3, store(rows).memory().single().entries.size)
    }
}
