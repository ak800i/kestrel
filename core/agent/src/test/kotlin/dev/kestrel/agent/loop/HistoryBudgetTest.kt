package dev.kestrel.agent.loop

import dev.kestrel.agent.loop.HistoryBudget.Stage
import dev.kestrel.agent.observe.ObservationBuilder
import dev.kestrel.agent.port.RoleModel
import dev.kestrel.agent.testing.ScriptedModel
import dev.kestrel.providers.chat.RequestStyle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HistoryBudgetTest {
    private fun model(window: Int?, promptLimit: Int? = null) =
        RoleModel("Model", "model", RequestStyle.CHAT_COMPLETIONS, window, promptLimit = promptLimit, takesImages = false, signedThinking = false)

    private fun budget(window: Int?, fixed: Int = 6_000, localOllama: Boolean = false, chosen: Int? = null, promptLimit: Int? = null) =
        HistoryBudget.of(model(window, promptLimit), localOllama, fixed, chosen)

    // Plan 9A, Task 5, behaviour 8: decision 1's one rule, from the window of the model that gets the request.
    @Test
    fun theBudgetIsAQuarterOfTheWindowWithinItsFloorAndCeiling() {
        val floor = 6_000 + 2 * ObservationBuilder.TOKEN_CAP + Conversation.MAX_OUTPUT_TOKENS
        assertEquals(15_096, floor)

        val large = budget(400_000)!!
        assertEquals(64_000, large.tokens)
        assertEquals(400_000 - Conversation.MAX_OUTPUT_TOKENS, large.ceiling)
        assertEquals(32_000, budget(128_000)!!.tokens)
        val unknown = budget(null)!!
        assertEquals(32_000, unknown.tokens)
        assertNull(unknown.ceiling)

        // A 32,000-token window's base of 8,000 is below the floor, which still fits its ceiling.
        val small = budget(32_000)!!
        assertEquals(floor, small.tokens)
        assertEquals(27_904, small.ceiling)
        // A 12,000-token window's ceiling is below the floor of a 6,000-token fixed part.
        assertNull(budget(12_000))

        // A fixed part of 20,000 tokens, more than half of the base: the budget still holds two full observations and the
        // reply, and the compaction's marks lie above the fixed part.
        val heavy = budget(128_000, fixed = 20_000)!!
        assertEquals(32_000, heavy.tokens)
        assertTrue(heavy.tokens >= 20_000 + 2 * ObservationBuilder.TOKEN_CAP + Conversation.MAX_OUTPUT_TOKENS)
        assertEquals(26_000, heavy.lowWater(Stage.SCREENS))
        assertEquals(29_000, heavy.lowWater(Stage.FACTS))
        assertEquals(26_000, heavy.lowWater(Stage.STEPS))
    }

    // Behaviour 8's local Ollama model: 0.9 of its window, at most 32,768 tokens, which is also its window when unknown, holds
    // the request and the reply (num_ctx), so its ceiling of 29,491 less the reply is its budget, today's rule.
    @Test
    fun aLocalOllamaModelsBudgetIsItsCeiling() {
        for (window in listOf(32_768, null, 128_000)) {
            val ollama = budget(window, localOllama = true)!!
            assertEquals(25_395, ollama.tokens)
            assertEquals(25_395, ollama.ceiling)
        }
        // 8,192 tokens: 0.9 of it is 7,372, whose ceiling lies below the floor of any fixed part, so the task cannot start.
        assertNull(budget(8_192, localOllama = true))
    }

    @Test
    fun theMarksAreHalfAndThreeQuartersOfTheRoom() {
        val budget = budget(128_000, fixed = 8_000)!!

        assertEquals(8_000 + 12_000, budget.lowWater(Stage.SCREENS))
        assertEquals(8_000 + 18_000, budget.lowWater(Stage.FACTS))
        assertEquals(8_000 + 12_000, budget.lowWater(Stage.STEPS))
    }

    // Plan 9A, Task 5B, behaviour 2: Automatic is the default, a profile's model information without a number, and it keeps
    // Task 5's budgets for the windows of Task 5's behaviour 8.
    @Test
    fun automaticIsTheDefaultAndKeepsTheBudgetOfTheWindow() {
        val automatic = ScriptedModel.INFO.historyBudget
        assertNull(automatic)

        assertEquals(64_000, budget(400_000, chosen = automatic)!!.tokens)
        assertEquals(32_000, budget(128_000, chosen = automatic)!!.tokens)
        assertEquals(32_000, budget(null, chosen = automatic)!!.tokens)
        assertEquals(15_096, budget(32_000, chosen = automatic)!!.tokens)
        assertNull(budget(12_000, chosen = automatic))
        assertEquals(25_395, budget(null, localOllama = true, chosen = automatic)!!.tokens)
    }

    // Behaviour 3: the owner's number replaces the base and is still kept within the model's ceiling and the request's floor.
    @Test
    fun aChosenNumberReplacesTheBaseWithinTheCeilingAndTheFloor() {
        val capped = budget(128_000, chosen = 400_000)!!
        assertEquals(123_904, capped.tokens)
        assertEquals(123_904, capped.ceiling)
        assertEquals(400_000, budget(1_000_000, chosen = 400_000)!!.tokens)
        // The page's least number, 16,000, below the floor of a 20,000-token fixed part.
        assertEquals(20_000 + 2 * ObservationBuilder.TOKEN_CAP + Conversation.MAX_OUTPUT_TOKENS, budget(128_000, fixed = 20_000, chosen = 16_000)!!.tokens)
        assertEquals(16_000, budget(128_000, fixed = 2_000, chosen = 16_000)!!.tokens)
        // A number cannot make a model hold a task whose floor passes its window.
        assertNull(budget(12_000, chosen = 400_000))
    }

    // Behaviour 4: a model that reports no window may have a small one, so a chosen number is capped there by Automatic's
    // value, and a local Ollama model keeps its num_ctx rule; the floor still holds.
    @Test
    fun aChosenNumberForAModelWithoutAWindowIsCappedByAutomaticsValue() {
        val unknown = budget(null, chosen = 200_000)!!
        assertEquals(32_000, unknown.tokens)
        assertNull(unknown.ceiling)
        assertEquals(16_000, budget(null, fixed = 2_000, chosen = 16_000)!!.tokens)
        assertEquals(30_000 + 2 * ObservationBuilder.TOKEN_CAP + Conversation.MAX_OUTPUT_TOKENS, budget(null, fixed = 30_000, chosen = 200_000)!!.tokens)
        assertEquals(25_395, budget(null, localOllama = true, chosen = 200_000)!!.tokens)
        assertEquals(20_000, budget(null, localOllama = true, chosen = 20_000)!!.tokens)
        assertEquals(32_000, budget(null)!!.tokens)
    }

    // Decision 1: a provider that reports the most that a request may hold (Copilot's max_prompt_tokens) caps the request
    // below the window less the reply, so a chosen number never makes a request that the provider refuses; a prompt limit
    // above the window less the reply changes nothing, and a model with only a prompt limit takes a chosen number up to it.
    @Test
    fun theProvidersPromptLimitCapsTheCeiling() {
        val luna = budget(400_000, chosen = 400_000, promptLimit = 272_000)!!
        assertEquals(272_000, luna.ceiling)
        assertEquals(272_000, luna.tokens)
        assertEquals(64_000, budget(400_000, promptLimit = 272_000)!!.tokens)
        assertEquals(272_000, HistoryBudget.ceiling(400_000, 272_000, localOllama = false))

        assertEquals(123_904, budget(128_000, chosen = 400_000, promptLimit = 200_000)!!.ceiling)
        assertEquals(123_904, HistoryBudget.ceiling(128_000, null, localOllama = false))

        val promptOnly = budget(null, chosen = 200_000, promptLimit = 150_000)!!
        assertEquals(150_000, promptOnly.ceiling)
        assertEquals(150_000, promptOnly.tokens)
        assertNull(HistoryBudget.ceiling(null, null, localOllama = false))
    }

    // Behaviour 6: the compaction's marks are those of the budget in force, here the owner's 100,000 tokens.
    @Test
    fun theMarksFollowTheChosenBudget() {
        val budget = budget(1_000_000, fixed = 8_000, chosen = 100_000)!!

        assertEquals(100_000, budget.tokens)
        assertEquals(8_000 + 46_000, budget.lowWater(Stage.SCREENS))
        assertEquals(8_000 + 69_000, budget.lowWater(Stage.FACTS))
        assertEquals(8_000 + 46_000, budget.lowWater(Stage.STEPS))
    }
}
