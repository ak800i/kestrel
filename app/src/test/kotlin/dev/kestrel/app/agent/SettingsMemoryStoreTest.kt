package dev.kestrel.app.agent

import dev.kestrel.agent.memory.Routine
import dev.kestrel.agent.memory.RoutineStep
import dev.kestrel.app.SettingKeys
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingsMemoryStoreTest {
    private val settings = MemorySettings.store()
    private val approvals = mutableListOf<Pair<String, String>>()
    private val memory = SettingsMemoryStore(settings, { p, id -> (p to id) in approvals }, { p, id -> approvals += p to id })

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
        val settings = MemorySettings.store {
            if (holdNextWrite) {
                holdNextWrite = false
                release.await()
            }
        }
        val memory = SettingsMemoryStore(settings, { _, _ -> false }, { _, _ -> })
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
        assertEquals(listOf("one"), settings.get(SettingKeys.ROUTINES).map { it.name })
        release.complete(Unit)
        val result = change.await()
        saved.join()

        assertEquals(1, result)
        assertEquals(listOf("one", "three", "two"), memory.routines().map { it.name })
        assertTrue(SettingsMemoryStore.sameKey("Tomorrow  Morning!", "tomorrow morning"))
        assertFalse(SettingsMemoryStore.sameKey("tomorrow evening", "tomorrow morning"))
    }

    private fun routine(name: String) = Routine(name, listOf("run $name"), emptyList(), emptyList())
}
