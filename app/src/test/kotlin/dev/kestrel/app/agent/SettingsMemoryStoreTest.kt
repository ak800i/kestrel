package dev.kestrel.app.agent

import dev.kestrel.agent.guidance.CustomizationContext
import dev.kestrel.agent.memory.Routine
import dev.kestrel.agent.memory.RoutineStep
import dev.kestrel.app.SettingKeys
import dev.kestrel.app.customization.LegacyKeys
import dev.kestrel.app.customization.SettingsLegacyMemory
import dev.kestrel.app.customization.SettingsTransaction
import dev.kestrel.customization.conversion.ConversionDomain
import dev.kestrel.customization.conversion.DomainOutcome
import dev.kestrel.customization.conversion.LegacyFact
import dev.kestrel.customization.conversion.LegacyFactKind
import dev.kestrel.customization.conversion.LegacyMemory
import dev.kestrel.customization.conversion.MemoryConversion
import dev.kestrel.customization.store.CustomizationRows
import dev.kestrel.customization.store.CustomizationStore
import dev.kestrel.customization.testing.MemoryRows
import dev.kestrel.privacy.settings.StoredSetting
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingsMemoryStoreTest {
    private val table = MemorySettings.table()
    private val settings = table.store
    private val transactions = table.transactions()
    private val approvals = mutableListOf<Pair<String, String>>()
    private val reports = mutableListOf<Pair<String, Throwable>>()
    private val rows = MemoryRows()
    private val customizations = CustomizationStore(CustomizationContext.Owner, rows, { 1_000L }, { "id" })

    // The store's deletion of the old memory takes the routines' two keys in the same database and marks their domain
    // (plan 8F), as CustomizationStore.deleteOldMemory does over this context's settings in one transaction of them.
    private val memory = SettingsMemoryStore(
        settings,
        transactions,
        {
            customizations.deleteOldMemory()
            transactions.write { MemoryConversion.deleteOld(SettingsLegacyMemory(it)) }
        },
        { p, id -> (p to id) in approvals },
        { p, id -> approvals += p to id },
        { what, error -> reports += what to error },
    )

    @Test
    fun theSignaturesCountAndTheFoundContactsKeepTheNewestTwenty() = runTest {
        assertEquals(1, memory.countSignature("open-viber"))
        assertEquals(2, memory.countSignature("open-viber"))
        memory.addFoundContacts((1..19).map { "Person $it" })
        memory.addFoundContacts(listOf("Ana", "Person 3", "Marko"))

        val found = memory.foundContacts()
        assertEquals(20, found.size)
        assertEquals(listOf("Marko", "Person 3", "Ana", "Person 19"), found.take(4))
    }

    @Test
    fun deleteAllEmptiesEveryStoreOfMemoryAndTheApprovalsAreTheGraphs() = runTest {
        memory.saveRoutine(Routine("morning", listOf("good morning"), emptyList(), emptyList()))
        memory.countSignature("open-viber")
        memory.addFoundContacts(listOf("Ana"))
        memory.approveScreenshots("org.mozilla.firefox", "github-copilot")
        assertEquals(1, memory.routines().size)

        memory.deleteAll()

        assertEquals(emptyList<Routine>(), memory.routines())
        assertEquals(emptyMap<String, Int>(), memory.signatures())
        assertEquals(emptyList<String>(), memory.foundContacts())
        assertTrue(memory.screenshotApproved("org.mozilla.firefox", "github-copilot"))
    }

    // Task 13's review of plan 8E: "Delete all memory" before the conversion deletes 1.1.0's facts, aliases and route
    // notes, also a key that cannot be read, and marks their domains, so that no later conversion brings them back.
    @Test
    fun deleteAllDeletesTheOldMemoryThatWaitsForItsConversion() = runTest {
        rows.legacyFacts = listOf(LegacyFact("mom", "contact Mama", LegacyFactKind.ALIAS))
        rows.legacyUnreadable = setOf(MemoryRows.Key.ROUTE_NOTES)
        assertEquals(1, rows.legacyFacts!!.size)

        memory.deleteAll()

        assertNull(rows.legacyFacts)
        assertEquals(emptySet<MemoryRows.Key>(), rows.legacyUnreadable)
        val report = MemoryConversion(rows, { 1_000L }).run()
        assertEquals(listOf(DomainOutcome.Earlier(ConversionDomain.FACTS), DomainOutcome.Earlier(ConversionDomain.ROUTE_NOTES)), report.outcomes)
        assertEquals(emptyList<Any>(), customizations.memory())
    }

    @Test
    fun aRenamedRoutineKeepsItsStepsAndReplacesARoutineOfTheNewName() = runTest {
        val step = RoutineStep("open_app", arguments = null)
        memory.saveRoutine(Routine("morning", listOf("good morning"), emptyList(), listOf(step, step)))
        memory.saveRoutine(Routine("evening", listOf("good evening"), emptyList(), emptyList()))
        memory.saveRoutine(Routine("Morning news", listOf("news"), emptyList(), emptyList()))

        memory.replaceRoutine("Morning", Routine("morning news", listOf("read the news", "news please"), emptyList(), emptyList()))

        assertEquals(
            listOf(Routine("morning news", listOf("read the news", "news please"), emptyList(), listOf(step, step)), Routine("evening", listOf("good evening"), emptyList(), emptyList())),
            memory.routines(),
        )
    }

    // Review I3 of plan 8C's Task 12: one change of the routines runs under the store's one lock, so that a routine that a
    // round saves meanwhile waits for it and is never lost. The change's write is held, so the save runs while the change
    // is under way (review N5 of the re-check).
    @Test
    fun oneChangeOfTheEntriesHoldsTheLockAndARoutineSavedMeanwhileIsKept() = runTest {
        val release = CompletableDeferred<Unit>()
        var holdNextWrite = false
        val table = MemorySettings.table()
        val settings = table.store
        val memory = SettingsMemoryStore(
            settings,
            table.transactions {
                if (holdNextWrite) {
                    holdNextWrite = false
                    release.await()
                }
            },
            {},
            { _, _ -> false },
            { _, _ -> },
            { _, error -> throw error },
        )
        memory.saveRoutine(routine("one"))
        holdNextWrite = true
        val change = async {
            memory.changeEntries { entries -> entries.copy(routines = entries.routines + routine("three")) to entries.routines.size }
        }
        runCurrent()
        assertFalse(holdNextWrite)

        val saved = launch { memory.saveRoutine(routine("two")) }
        runCurrent()
        assertFalse(saved.isCompleted)
        assertEquals(listOf("one"), (settings.read(LegacyKeys.ROUTINES) as StoredSetting.Value).value.map { it.name })
        release.complete(Unit)
        val result = change.await()
        saved.join()

        assertEquals(1, result)
        assertEquals(listOf("one", "three", "two"), memory.routines().map { it.name })
        assertTrue(SettingsMemoryStore.sameKey("Tomorrow  Morning!", "tomorrow morning"))
        assertFalse(SettingsMemoryStore.sameKey("tomorrow evening", "tomorrow morning"))
    }

    // Plan 8F (review C1): the routines wait for their conversion in 1.1.0's keys, so a damaged row of either is read as
    // nothing to match or offer by, is reported by its class, and refuses every write, and its stored bytes stay as they
    // were, where SettingsStore.get would have deleted it.
    @Test
    fun aDamagedRoutinesOrSignaturesRowIsReadAsNothingRefusesEveryWriteAndStays() = runTest {
        memory.saveRoutine(routine("morning"))
        memory.countSignature("open-viber")
        val routines = table.damage(LegacyKeys.ROUTINES.name)

        assertEquals(emptyList<Routine>(), memory.routines())
        assertTrue(runCatching { memory.saveRoutine(routine("evening")) }.exceptionOrNull() is UnreadableSettingException)
        assertTrue(runCatching { memory.deleteRoutine("morning") }.exceptionOrNull() is UnreadableSettingException)
        assertTrue(runCatching { memory.replaceRoutine("morning", routine("evening")) }.exceptionOrNull() is UnreadableSettingException)
        assertTrue(runCatching { memory.changeEntries { MemoryEntries(listOf(routine("evening"))) to Unit } }.exceptionOrNull() is UnreadableSettingException)
        assertTrue(runCatching { memory.changeEntriesComparing { MemoryEntries(listOf(routine("evening"))) to Unit } }.exceptionOrNull() is UnreadableSettingException)
        assertTrue(runCatching { memory.writableEntries() }.exceptionOrNull() is UnreadableSettingException)
        assertTrue(runCatching { memory.entries() }.exceptionOrNull() is UnreadableSettingException)

        assertArrayEquals(routines, table.payload(LegacyKeys.ROUTINES.name))
        assertEquals(listOf("Reading the saved routines") + List(6) { "Changing the saved routines" }, reports.map { it.first })
        assertTrue(reports.all { (_, error) -> error is UnreadableSettingException && error.setting == "routines" && error.reason == StoredSetting.Reason.AUTHENTICATION })

        reports.clear()
        val signatures = table.damage(LegacyKeys.SIGNATURES.name)

        assertEquals(emptyMap<String, Int>(), memory.signatures())
        assertTrue(runCatching { memory.countSignature("open-viber") }.exceptionOrNull() is UnreadableSettingException)

        assertArrayEquals(signatures, table.payload(LegacyKeys.SIGNATURES.name))
        assertEquals(listOf("Reading the routines' signature counts", "Counting a routine's signature"), reports.map { it.first })
        assertTrue(reports.all { (_, error) -> (error as UnreadableSettingException).setting == "routine-signatures" })
    }

    // Review I1 of plan 8F's Task 5: the conversion's markers are read strictly by every write of the old routine keys,
    // so a damaged marker row refuses the write, which leaves the routines and the markers' bytes as they were.
    @Test
    fun aDamagedMarkersRowRefusesEveryWriteOfTheRoutinesAndStays() = runTest {
        memory.saveRoutine(routine("morning"))
        settings.set(SettingKeys.CUSTOMIZATION_CONVERTED, emptyList())
        val routines = table.payload(LegacyKeys.ROUTINES.name)
        val markers = table.damage(SettingKeys.CUSTOMIZATION_CONVERTED.name)

        for (write in listOf<suspend () -> Unit>(
            { memory.saveRoutine(routine("evening")) },
            { memory.countSignature("open-viber") },
            { memory.deleteRoutine("morning") },
            { memory.changeEntriesComparing { MemoryEntries(emptyList()) to Unit } },
            { memory.writableEntries() },
        )) {
            val error = runCatching { write() }.exceptionOrNull()
            assertEquals("customization-converted", (error as UnreadableSettingException).setting)
        }

        assertArrayEquals(markers, table.payload(SettingKeys.CUSTOMIZATION_CONVERTED.name))
        assertArrayEquals(routines, table.payload(LegacyKeys.ROUTINES.name))
        assertNull(table.payload(LegacyKeys.SIGNATURES.name))
        assertEquals(5, reports.size)
    }

    // Review I1 of plan 8F's Task 5: a count whose transaction is held while "Delete all customizations" runs in the same
    // database waits for it or runs before it, never between its read and its write, so the deletion leaves both of the
    // routines' keys absent. The hold covers a write outside the transaction too, as the settings store's own.
    @Test
    fun aCountHeldWhileDeleteAllRunsLeavesBothKeysAbsent() = runTest {
        val release = CompletableDeferred<Unit>()
        var hold = false
        val gate: suspend () -> Unit = {
            if (hold) {
                hold = false
                release.await()
            }
        }
        val table = MemorySettings.table(gate)
        val transactions = table.transactions(gate)
        val memory = SettingsMemoryStore(table.store, transactions, {}, { _, _ -> false }, { _, _ -> }, { _, error -> throw error })
        memory.saveRoutine(routine("morning"))
        memory.countSignature("open-viber")
        val customizations = CustomizationStore(CustomizationContext.Owner, SettingsRows(MemoryRows(), transactions), { 1_000L })

        hold = true
        val counting = async { runCatching { memory.countSignature("open-viber") } }
        runCurrent()
        assertFalse(hold)
        val deleting = async { customizations.deleteAll() }
        runCurrent()
        release.complete(Unit)
        counting.await()
        assertTrue(deleting.await())

        assertNull(table.payload(LegacyKeys.ROUTINES.name))
        assertNull(table.payload(LegacyKeys.SIGNATURES.name))
    }

    // Review I1 of plan 8F's Task 5: after "Delete all memory" the routines' domain is marked converted, so a save or a
    // count is refused, reported by its class and writes nothing: no routine lands in a key that no conversion moves.
    @Test
    fun aSaveAfterTheOldMemoryWasDeletedIsRefusedAndWritesNothing() = runTest {
        memory.saveRoutine(routine("morning"))
        memory.deleteAll()

        val saving = runCatching { memory.saveRoutine(routine("evening")) }.exceptionOrNull()
        val counting = runCatching { memory.countSignature("open-viber") }.exceptionOrNull()

        assertEquals(RoutineWriteRefusedException.Why.CONVERTED, (saving as RoutineWriteRefusedException).why)
        assertEquals(RoutineWriteRefusedException.Why.CONVERTED, (counting as RoutineWriteRefusedException).why)
        assertNull(table.payload(LegacyKeys.ROUTINES.name))
        assertNull(table.payload(LegacyKeys.SIGNATURES.name))
        assertEquals(listOf("Changing the saved routines", "Counting a routine's signature"), reports.map { it.first })
        assertFalse(memory.deleteRoutine("evening"))
    }

    // Review I1 of plan 8F's Task 5: the canaries' change computes its routines while it runs their store's transaction,
    // outside the settings' one, so its write compares the row with what it read: a change of another transaction
    // meanwhile refuses it, and the row stays as that transaction left it.
    @Test
    fun aComparingChangeRefusesWhenTheRowChangedBetweenItsReadAndItsWrite() = runTest {
        memory.saveRoutine(routine("morning"))
        val computed = CompletableDeferred<Unit>()
        val proceed = CompletableDeferred<Unit>()
        val change = async {
            runCatching {
                memory.changeEntriesComparing { entries ->
                    computed.complete(Unit)
                    proceed.await()
                    entries.copy(routines = entries.routines + routine("canary")) to Unit
                }
            }
        }
        computed.await()
        transactions.write { it.set(LegacyKeys.ROUTINES, listOf(routine("theirs"))) }
        val theirs = table.payload(LegacyKeys.ROUTINES.name)
        proceed.complete(Unit)

        val refused = change.await().exceptionOrNull()
        assertEquals(RoutineWriteRefusedException.Why.CHANGED, (refused as RoutineWriteRefusedException).why)
        assertArrayEquals(theirs, table.payload(LegacyKeys.ROUTINES.name))
        assertEquals(listOf("theirs"), memory.routines().map { it.name })
        assertEquals(listOf("Changing the saved routines"), reports.map { it.first })

        memory.changeEntriesComparing { entries -> entries.copy(routines = entries.routines + routine("canary")) to Unit }
        assertNotNull(memory.routines().firstOrNull { it.name == "canary" })
    }

    private fun routine(name: String) = Routine(name, listOf("run $name"), emptyList(), emptyList())

    // Rows whose deletion of everything runs the old memory's part in one transaction of [settings], as
    // RoomCustomizationRows' does in the archive's.
    private class SettingsRows(private val rows: MemoryRows, private val settings: SettingsTransaction) : CustomizationRows by rows {
        override suspend fun deleteAll(old: (LegacyMemory) -> Unit): Boolean {
            settings.write { old(SettingsLegacyMemory(it)) }
            return rows.deleteAll {}
        }
    }
}
