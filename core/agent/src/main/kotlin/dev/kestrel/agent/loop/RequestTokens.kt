package dev.kestrel.agent.loop

import dev.kestrel.agent.observe.ScreenText
import dev.kestrel.providers.chat.AssistantPart
import dev.kestrel.providers.chat.ChatMessage
import dev.kestrel.providers.chat.ChatRequest
import dev.kestrel.providers.chat.Part

/**
 * The one count of a request's tokens (plan 9A, Task 4): spec 11.3's estimate of what a request sends, by
 * [ScreenText.tokens], which the conversation's budget checks (D32 item 10) and the scripted model reports as its usage,
 * and the part of it that a provider's prefix cache serves from the previous request to the same model.
 */
object RequestTokens {
    /** An image's tokens, which the estimate counts flat, whatever its size. */
    private const val IMAGE_TOKENS = 1_000

    /** The request's tokens: its fixed part (the tools, the system prompt and the context) and every message. */
    fun of(request: ChatRequest): Int = fixed(request) + request.messages.sumOf(::of)

    /**
     * One message's tokens: a text by its words, an image flat; an answer's text, each call by its name and arguments and
     * its reasoning by its payload; a tool's result by its text.
     */
    fun of(message: ChatMessage): Int = when (message) {
        is ChatMessage.User -> message.parts.sumOf { if (it is Part.Text) ScreenText.tokens(it.text) else IMAGE_TOKENS }
        is ChatMessage.Assistant -> message.parts.sumOf {
            when (it) {
                is AssistantPart.Text -> ScreenText.tokens(it.text)
                is AssistantPart.ToolCall -> ScreenText.tokens(it.name + it.arguments.toString())
                is AssistantPart.Reasoning -> ScreenText.tokens(it.state.payload.toString())
            }
        }
        is ChatMessage.ToolResult -> ScreenText.tokens(message.text)
    }

    /**
     * The tokens of [current] that a provider's prefix cache serves after [previous], the last request that the same model
     * answered (null: none, so nothing). The fixed part comes first in every request and never changes within a run, so
     * it is served whole, or not at all when it differs. After it come the messages from the first on, each while it is
     * the same in both requests, up to the previous request's cache point ([ChatRequest.cacheAfter]; none: the fixed part
     * only), because a prefix cache stops at the first difference and holds only what the previous request marked.
     */
    fun cached(previous: ChatRequest?, current: ChatRequest): Int {
        if (previous == null) return 0
        if (previous.tools != current.tools || previous.system != current.system || previous.context != current.context) return 0
        var total = fixed(current)
        val last = minOf(previous.cacheAfter ?: return total, previous.messages.lastIndex, current.messages.lastIndex)
        for (index in 0..last) {
            if (previous.messages[index] != current.messages[index]) break
            total += of(current.messages[index])
        }
        return total
    }

    private fun fixed(request: ChatRequest): Int =
        request.tools.sumOf { ScreenText.tokens(it.name + it.description + it.parameters.toString()) } +
            ScreenText.tokens(request.system) + ScreenText.tokens(request.context.orEmpty())
}
