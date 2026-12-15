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
        val windows = ModelWindows(lightweight = ModelWindow(128_000), versatile = ModelWindow(1_000_000), localOllama = false)
        assertEquals(
            listOf(
                "Lightweight model's window: 128,000 tokens.",
                "Versatile model's window: 1,000,000 tokens.",
                "Automatic keeps as much of a long task as the model accepts. A chosen number can only be lower: each step costs less, but Kestrel remembers less of a long task.",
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
        val small = ModelWindows(lightweight = ModelWindow(8_192), versatile = ModelWindow(16_384), localOllama = false)
        assertEquals(
            "These models' windows are too small for a chosen number, so Kestrel uses Automatic.",
            HistoryBudgetField.save(automatic = false, "16,000", small, saved::add),
        )
        assertNull(HistoryBudgetField.save(automatic = true, "16,000", small, saved::add))
        assertEquals(HistoryBudgetChoice.Automatic, saved.last())
        assertEquals(4, saved.size)
    }

    // Behaviour 7, a model without a reported window: with neither window the page accepts up to Automatic's 32,000 tokens,
    // because a chosen number can only be lower than Automatic; with one, the other's window less the reply; either way it
    // says that a larger number applies only where a window is reported.
    @Test
    fun aModelWithoutAReportedWindowIsUnknownAndThePageSaysWhereTheNumberApplies() = runTest {
        val note = "A model that reports no window keeps to Automatic's 32,000 tokens, so a larger number applies only to a model that reports its window."
        val neither = ModelWindows(lightweight = ModelWindow(null), versatile = ModelWindow(null), localOllama = false)
        assertEquals(
            listOf(
                "Lightweight model's window: unknown.",
                "Versatile model's window: unknown.",
                "Automatic keeps as much of a long task as the model accepts. A chosen number can only be lower: each step costs less, but Kestrel remembers less of a long task.",
                note,
            ),
            HistoryBudgetField.lines(neither),
        )
        val saved = mutableListOf<HistoryBudgetChoice>()

        assertNull(HistoryBudgetField.save(automatic = false, "32,000", neither, saved::add))
        assertEquals("Type a number of tokens from 16,000 to 32,000.", HistoryBudgetField.save(automatic = false, "32,001", neither, saved::add))
        val one = ModelWindows(lightweight = ModelWindow(200_000), versatile = ModelWindow(null), localOllama = false)
        assertEquals(note, HistoryBudgetField.lines(one).last())
        assertNull(HistoryBudgetField.save(automatic = false, "195,904", one, saved::add))
        assertEquals("Type a number of tokens from 16,000 to 195,904.", HistoryBudgetField.save(automatic = false, "195,905", one, saved::add))

        assertEquals(listOf(HistoryBudgetChoice.Tokens(32_000), HistoryBudgetChoice.Tokens(195_904)), saved)
    }

    // Plan 9A, decision 1: a model whose provider reports the most that a request may hold (Copilot's max_prompt_tokens)
    // shows it with its window, and the page's maximum is that model's cap by the agent's rule, never above the limit; with
    // only a prompt limit, the model has a cap and the page says nothing of a missing window.
    @Test
    fun thePagesMaximumKeepsToTheProvidersPromptLimit() = runTest {
        val copilot = ModelWindows(lightweight = ModelWindow(400_000, promptLimit = 272_000), versatile = ModelWindow(200_000), localOllama = false)
        assertEquals(
            listOf(
                "Lightweight model's window: 400,000 tokens; a request may hold up to 272,000 tokens.",
                "Versatile model's window: 200,000 tokens.",
                "Automatic keeps as much of a long task as the model accepts. A chosen number can only be lower: each step costs less, but Kestrel remembers less of a long task.",
            ),
            HistoryBudgetField.lines(copilot),
        )
        val saved = mutableListOf<HistoryBudgetChoice>()

        assertNull(HistoryBudgetField.save(automatic = false, "272,000", copilot, saved::add))
        assertEquals("Type a number of tokens from 16,000 to 272,000.", HistoryBudgetField.save(automatic = false, "272,001", copilot, saved::add))
        val promptOnly = ModelWindows(lightweight = ModelWindow(null, promptLimit = 100_000), versatile = ModelWindow(null, promptLimit = 90_000), localOllama = false)
        assertEquals("Lightweight model's window: unknown; a request may hold up to 100,000 tokens.", HistoryBudgetField.lines(promptOnly).first())
        assertEquals(HistoryBudgetField.COST, HistoryBudgetField.lines(promptOnly).last())
        assertEquals("Type a number of tokens from 16,000 to 100,000.", HistoryBudgetField.save(automatic = false, "100,001", promptOnly, saved::add))

        assertEquals(listOf(HistoryBudgetChoice.Tokens(272_000)), saved)
    }

    // Spec 10.6 and 11.2: the page takes each model's cap from the agent's one rule (HistoryBudget.ceiling), so on a local
    // Ollama server, whose num_ctx holds the request and the reply, it accepts only what a request there holds, also for a
    // model that reports no window, and says up to where a chosen number applies in full.
    @Test
    fun onALocalOllamaServerThePageAcceptsWhatTheAgentsCapAllows() = runTest {
        val large = ModelWindows(lightweight = ModelWindow(8_192), versatile = ModelWindow(128_000), localOllama = true)
        assertEquals(
            listOf(
                "Lightweight model's window: 8,192 tokens.",
                "Versatile model's window: 128,000 tokens.",
                "Automatic keeps as much of a long task as the model accepts. A chosen number can only be lower: each step costs less, but Kestrel remembers less of a long task.",
                "On a local Ollama server, a chosen number applies in full only up to 3,276 tokens for the lightweight model and 25,395 for the versatile model.",
            ),
            HistoryBudgetField.lines(large),
        )
        val saved = mutableListOf<HistoryBudgetChoice>()

        assertNull(HistoryBudgetField.save(automatic = false, "25,395", large, saved::add))
        assertEquals("Type a number of tokens from 16,000 to 25,395.", HistoryBudgetField.save(automatic = false, "25,396", large, saved::add))
        val unknown = ModelWindows(lightweight = ModelWindow(null), versatile = ModelWindow(null), localOllama = true)
        assertEquals(
            "On a local Ollama server, a chosen number applies in full only up to 25,395 tokens for the lightweight model and 25,395 for the versatile model.",
            HistoryBudgetField.lines(unknown).last(),
        )
        assertEquals("Type a number of tokens from 16,000 to 25,395.", HistoryBudgetField.save(automatic = false, "1,000,000", unknown, saved::add))
        val small = ModelWindows(lightweight = ModelWindow(8_192), versatile = ModelWindow(16_384), localOllama = true)
        assertEquals(
            "These models' windows are too small for a chosen number, so Kestrel uses Automatic.",
            HistoryBudgetField.save(automatic = false, "16,000", small, saved::add),
        )

        assertEquals(listOf(HistoryBudgetChoice.Tokens(25_395)), saved)
    }
}
