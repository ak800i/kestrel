package dev.kestrel.app.conversation.screen

import dev.kestrel.agent.port.ModelChoice
import dev.kestrel.app.agent.PickerModel
import dev.kestrel.app.agent.PickerProfile
import dev.kestrel.providers.catalog.ModelEntry
import dev.kestrel.providers.cost.Price
import dev.kestrel.providers.cost.PriceChoice
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.IOException

/** The model picker's reads (spec 22.2.6; review M5 of plan 8B). */
class PickerReadsTest {
    private val copilot = PickerProfile("profile-1", "Copilot", listOf(PickerModel(ModelChoice.Pinned("profile-1", "gpt-6-luna"), ModelEntry("gpt-6-luna", "GPT-6 Luna"), PriceChoice(Price.FREE, known = true))))
    private val reported = mutableListOf<String>()

    // A read that fails keeps the last models, says so and is reported by its class; the next read tries again.
    @Test
    fun aFailedReadKeepsTheLastModelsAndSaysSoUntilTheNextReadWorks() = runTest {
        val answers = ArrayDeque<() -> List<PickerProfile>>(listOf({ listOf(copilot) }, { throw IOException("the store failed") }, { emptyList() }))
        val reads = PickerReads(this, { answers.removeFirst()() }, { what, _ -> reported += what })

        reads.load()
        advanceUntilIdle()
        assertEquals(PickerChoices(listOf(copilot)), reads.choices.value)
        reads.load()
        advanceUntilIdle()
        assertEquals(PickerChoices(listOf(copilot), failed = true), reads.choices.value)
        assertEquals(listOf("Reading the picker's models"), reported)
        reads.load()
        advanceUntilIdle()
        assertEquals(PickerChoices(), reads.choices.value)
    }

    // A newer read replaces one that has not ended, so that the older never lands late.
    @Test
    fun aNewerReadReplacesOneThatHasNotEnded() = runTest {
        val slow = CompletableDeferred<List<PickerProfile>>()
        val answers = ArrayDeque<suspend () -> List<PickerProfile>>(listOf({ slow.await() }, { emptyList() }))
        val reads = PickerReads(this, { answers.removeFirst()() }, { what, _ -> reported += what })

        reads.load()
        advanceUntilIdle()
        reads.load()
        slow.complete(listOf(copilot))
        advanceUntilIdle()

        assertEquals(PickerChoices(), reads.choices.value)
        assertEquals(emptyList<String>(), reported)
    }
}
