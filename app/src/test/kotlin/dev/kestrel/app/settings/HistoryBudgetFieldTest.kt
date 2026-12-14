package dev.kestrel.app.settings

import dev.kestrel.providers.profiles.HistoryBudgetChoice
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class HistoryBudgetFieldTest {
    // Plan 9A, Task 5B, behaviour 7: the profile's page shows both models' windows and the cost line, accepts 16,000 up to the
    // larger window less the reply, refuses any other entry with a sentence, and saves only an accepted choice.
    @Test
    fun thePageShowsTheWindowsAndTheCostAcceptsItsRangeAndSavesTheChoice() = runTest {
        val windows = ModelWindows(lightweight = 128_000, versatile = 1_000_000, localOllama = false)
        assertEquals(
            listOf(
                "Lightweight model's window: 128,000 tokens.",
                "Versatile model's window: 1,000,000 tokens.",
                "A larger history lets Kestrel remember more of a long task, but every step costs more.",
            ),
            HistoryBudgetField.lines(windows),
        )
        val saved = mutableListOf<HistoryBudgetChoice>()

        assertNull(HistoryBudgetField.save(automatic = false, "16,000", windows, saved::add))
        assertNull(HistoryBudgetField.save(automatic = false, " 995 904 ", windows, saved::add))
        assertNull(HistoryBudgetField.save(automatic = true, "", windows, saved::add))
        val range = "Type a number of tokens from 16,000 to 995,904."
        for (refused in listOf("995,905", "15999", "99999999999999999999", "", "400k", "-20000")) {
            assertEquals(refused, range, HistoryBudgetField.save(automatic = false, refused, windows, saved::add))
        }

        assertEquals(listOf(HistoryBudgetChoice.Tokens(16_000), HistoryBudgetChoice.Tokens(995_904), HistoryBudgetChoice.Automatic), saved)
        // Two small windows leave no number from 16,000 up: only Automatic is saved.
        val small = ModelWindows(lightweight = 8_192, versatile = 16_384, localOllama = false)
        assertEquals(
            "These models' windows are too small for a chosen number, so Kestrel uses Automatic.",
            HistoryBudgetField.save(automatic = false, "16,000", small, saved::add),
        )
        assertNull(HistoryBudgetField.save(automatic = true, "16,000", small, saved::add))
        assertEquals(HistoryBudgetChoice.Automatic, saved.last())
        assertEquals(4, saved.size)
    }

    // Behaviour 7, a model without a reported window: with neither window the page accepts up to 1,000,000; with one, the
    // other's window less the reply; either way it says that a chosen number applies in full only where a window is reported.
    @Test
    fun aModelWithoutAReportedWindowIsUnknownAndThePageSaysWhereTheNumberApplies() = runTest {
        val note = "A chosen number applies in full only to a model that reports its window; for a model that reports none, Kestrel keeps to Automatic's budget."
        val neither = ModelWindows(lightweight = null, versatile = null, localOllama = false)
        assertEquals(
            listOf(
                "Lightweight model's window: unknown.",
                "Versatile model's window: unknown.",
                "A larger history lets Kestrel remember more of a long task, but every step costs more.",
                note,
            ),
            HistoryBudgetField.lines(neither),
        )
        val saved = mutableListOf<HistoryBudgetChoice>()

        assertNull(HistoryBudgetField.save(automatic = false, "1,000,000", neither, saved::add))
        assertEquals("Type a number of tokens from 16,000 to 1,000,000.", HistoryBudgetField.save(automatic = false, "1,000,001", neither, saved::add))
        val one = ModelWindows(lightweight = 200_000, versatile = null, localOllama = false)
        assertEquals(note, HistoryBudgetField.lines(one).last())
        assertNull(HistoryBudgetField.save(automatic = false, "195,904", one, saved::add))
        assertEquals("Type a number of tokens from 16,000 to 195,904.", HistoryBudgetField.save(automatic = false, "195,905", one, saved::add))

        assertEquals(listOf(HistoryBudgetChoice.Tokens(1_000_000), HistoryBudgetChoice.Tokens(195_904)), saved)
    }

    // Spec 10.6 and 11.2: the page takes each model's cap from the agent's one rule (HistoryBudget.ceiling), so on a local
    // Ollama server, whose num_ctx holds the request and the reply, it accepts only what a request there holds, also for a
    // model that reports no window, and says up to where a chosen number applies in full.
    @Test
    fun onALocalOllamaServerThePageAcceptsWhatTheAgentsCapAllows() = runTest {
        val large = ModelWindows(lightweight = 8_192, versatile = 128_000, localOllama = true)
        assertEquals(
            listOf(
                "Lightweight model's window: 8,192 tokens.",
                "Versatile model's window: 128,000 tokens.",
                "A larger history lets Kestrel remember more of a long task, but every step costs more.",
                "On a local Ollama server, a chosen number applies in full only up to 3,276 tokens for the lightweight model and 25,395 for the versatile model.",
            ),
            HistoryBudgetField.lines(large),
        )
        val saved = mutableListOf<HistoryBudgetChoice>()

        assertNull(HistoryBudgetField.save(automatic = false, "25,395", large, saved::add))
        assertEquals("Type a number of tokens from 16,000 to 25,395.", HistoryBudgetField.save(automatic = false, "25,396", large, saved::add))
        val unknown = ModelWindows(lightweight = null, versatile = null, localOllama = true)
        assertEquals(
            "On a local Ollama server, a chosen number applies in full only up to 25,395 tokens for the lightweight model and 25,395 for the versatile model.",
            HistoryBudgetField.lines(unknown).last(),
        )
        assertEquals("Type a number of tokens from 16,000 to 25,395.", HistoryBudgetField.save(automatic = false, "1,000,000", unknown, saved::add))
        val small = ModelWindows(lightweight = 8_192, versatile = 16_384, localOllama = true)
        assertEquals(
            "These models' windows are too small for a chosen number, so Kestrel uses Automatic.",
            HistoryBudgetField.save(automatic = false, "16,000", small, saved::add),
        )

        assertEquals(listOf(HistoryBudgetChoice.Tokens(25_395)), saved)
    }
}
