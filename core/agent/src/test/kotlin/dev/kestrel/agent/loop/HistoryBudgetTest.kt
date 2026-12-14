package dev.kestrel.agent.loop

import dev.kestrel.agent.loop.HistoryBudget.Stage
import dev.kestrel.agent.observe.ObservationBuilder
import dev.kestrel.agent.port.RoleModel
import dev.kestrel.providers.chat.RequestStyle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HistoryBudgetTest {
    private fun model(window: Int?) = RoleModel("Model", "model", RequestStyle.CHAT_COMPLETIONS, window, takesImages = false, signedThinking = false)

    private fun budget(window: Int?, fixed: Int = 6_000, localOllama: Boolean = false) = HistoryBudget.of(model(window), localOllama, fixed)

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
}
