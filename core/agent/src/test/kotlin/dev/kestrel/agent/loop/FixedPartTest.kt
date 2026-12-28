package dev.kestrel.agent.loop

import dev.kestrel.agent.observe.ObservationBuilder
import dev.kestrel.agent.prompt.SystemPrompt
import dev.kestrel.agent.tools.Capabilities
import dev.kestrel.agent.tools.Tools
import dev.kestrel.providers.chat.ChatRequest
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Spec 11.2: the tools and the system prompt, the part of every request that never changes, leave a local Ollama model
 * room for a short task's floor with [SPARE] tokens to spare (plan 9B, A83: at 16,318 fixed tokens every Ollama task ended
 * as context-too-small).
 */
class FixedPartTest {
    @Test
    fun theToolsAndThePromptLeaveALocalOllamaModelRoomForAShortTask() {
        val ceiling = HistoryBudget.ceiling(window = null, promptLimit = null, localOllama = true)!!
        for (capabilities in CAPABILITIES) {
            for (marked in listOf(false, true)) {
                val request = ChatRequest(
                    system = SystemPrompt.of(capabilities, marked),
                    messages = emptyList(),
                    tools = Tools.offered(capabilities),
                    maxOutputTokens = Conversation.MAX_OUTPUT_TOKENS,
                )
                val fixed = RequestTokens.of(request)
                val floor = fixed + SHORT_TASK + 2 * ObservationBuilder.TOKEN_CAP + Conversation.MAX_OUTPUT_TOKENS

                assertTrue("$capabilities, marked $marked: $fixed fixed tokens, floor $floor of $ceiling", ceiling - floor >= if (capabilities.files) SPARE_WITH_FILES else SPARE)
            }
        }
    }

    private companion object {
        // The context and the task message of a short command: LimitsTest's "Open Ana's chat" holds 74 tokens.
        const val SHORT_TASK = 200
        const val SPARE = 1_000

        // The six tools of All-files access, which the owner turns on himself (D56), take a part of what is spare.
        const val SPARE_WITH_FILES = 600

        // Only Copilot's profile has a web search, so no local model gets it beside the file tools.
        val CAPABILITIES = listOf(
            Capabilities(dataTools = true, web = true, webSearch = true), Capabilities(dataTools = true, web = true), Capabilities(dataTools = true),
            Capabilities(dataTools = false), Capabilities(dataTools = true, files = true), Capabilities(dataTools = true, web = true, files = true),
        )
    }
}
