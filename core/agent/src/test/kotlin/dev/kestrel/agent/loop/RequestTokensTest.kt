package dev.kestrel.agent.loop

import dev.kestrel.agent.observe.ScreenText
import dev.kestrel.providers.chat.AssistantPart
import dev.kestrel.providers.chat.ChatMessage
import dev.kestrel.providers.chat.ChatRequest
import dev.kestrel.providers.chat.Part
import dev.kestrel.providers.chat.ToolSpec
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Test

/** The part of a request that a provider's prefix cache can serve (plan 9A, Task 4; decision 4). */
class RequestTokensTest {
    private val tool = ToolSpec("tap", "Taps an element.", buildJsonObject { put("type", "object") })

    private fun user(text: String) = ChatMessage.User(listOf(Part.Text(text)))

    private fun call(id: String) = ChatMessage.Assistant(listOf(AssistantPart.ToolCall(id, "tap", buildJsonObject { put("target", 3) })))

    private fun result(id: String, text: String) = ChatMessage.ToolResult(id, "tap", text)

    private val task = user("Compare my meetings with my alarms")
    private val first = user("First screen: Calendar, 3 events")
    private val step1 = listOf(call("call-1"), result("call-1", "Step 1: opened Clock. Screen: 4 alarms"))
    private val step2 = listOf(call("call-2"), result("call-2", "Step 2: scrolled. Screen: 2 more alarms"))

    private fun request(messages: List<ChatMessage>, cacheAfter: Int?, context: String? = "Facts: none.", tools: List<ToolSpec> = listOf(tool)) =
        ChatRequest(system = "Kestrel's system prompt", messages = messages, tools = tools, maxOutputTokens = 100, context = context, cacheAfter = cacheAfter)

    // The fixed part by spec 11.3's count, written out on its own: the tools, the system prompt and the context.
    private fun fixed(request: ChatRequest): Int =
        request.tools.sumOf { ScreenText.tokens(it.name + it.description + it.parameters.toString()) } +
            ScreenText.tokens(request.system) + ScreenText.tokens(request.context.orEmpty())

    // These messages by spec 11.3's count: a text, a call by its name and arguments, a result by its text.
    private fun tokens(messages: List<ChatMessage>): Int = messages.sumOf { message ->
        when (message) {
            is ChatMessage.User -> message.parts.sumOf { ScreenText.tokens((it as Part.Text).text) }
            is ChatMessage.Assistant -> message.toolCalls.sumOf { ScreenText.tokens(it.name + it.arguments.toString()) }
            is ChatMessage.ToolResult -> ScreenText.tokens(message.text)
        }
    }

    @Test
    fun aFirstRequestHasNothingInTheCache() {
        val request = request(listOf(task, first), cacheAfter = 0)

        assertEquals(0, RequestTokens.cached(null, request))
    }

    // Behaviour 2: a request that appends to the previous one is served the fixed part and the messages that it shares with
    // it up to the previous request's cache point, also when it shares more after that point.
    @Test
    fun anAppendedRequestIsServedTheFixedPartAndItsSharedMessagesUpToThePreviousCachePoint() {
        val previous = request(listOf(task, first) + step1, cacheAfter = 1)
        val current = request(listOf(task, first) + step1 + step2, cacheAfter = 3)

        assertEquals(fixed(current) + tokens(listOf(task, first)), RequestTokens.cached(previous, current))
        val unmarked = request(listOf(task, first) + step1, cacheAfter = null)
        assertEquals(fixed(current), RequestTokens.cached(unmarked, current))
        val pastTheEnd = request(listOf(task, first), cacheAfter = 5)
        assertEquals(fixed(current) + tokens(listOf(task, first)), RequestTokens.cached(pastTheEnd, current))
    }

    // Behaviour 2: the cache serves a prefix, so it stops at the first message that differs although later ones are the
    // same, and a different fixed part serves nothing.
    @Test
    fun theCacheStopsAtTheFirstMessageThatDiffersAndADifferentFixedPartServesNothing() {
        val previous = request(listOf(task, first) + step1 + step2, cacheAfter = 5)
        val relabelled = listOf(step1[0], result("call-1", "Step 1: opened Clock."))
        val current = request(listOf(task, first) + relabelled + step2, cacheAfter = 5)

        assertEquals(fixed(current) + tokens(listOf(task, first, step1[0])), RequestTokens.cached(previous, current))
        assertEquals(0, RequestTokens.cached(previous, request(previous.messages, cacheAfter = 5, context = "Facts: one.")))
        assertEquals(0, RequestTokens.cached(previous, request(previous.messages, cacheAfter = 5, tools = emptyList())))
    }
}
