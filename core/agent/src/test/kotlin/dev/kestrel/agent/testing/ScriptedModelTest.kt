package dev.kestrel.agent.testing

import dev.kestrel.agent.loop.RequestTokens
import dev.kestrel.agent.observe.ScreenText
import dev.kestrel.providers.chat.AssistantPart
import dev.kestrel.providers.chat.ChatMessage
import dev.kestrel.providers.chat.ChatRequest
import dev.kestrel.providers.chat.Part
import dev.kestrel.providers.chat.Usage
import dev.kestrel.providers.profiles.ModelRole
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

/** A scripted reply's texts that its request must hold or must not hold (plan 7G; design 15.3 of sub-project 7). */
class ScriptedModelTest {
    @Test
    fun navigationWaitsForCurrentLabelsNotEarlierRequestsOrTheResultLine() = runTest {
        val script = """{"replies":[{"tool":"wait","arguments":{"seconds":2,"reason":"read the screen"},"untilShown":{"labels":["A","5 minutes before"],"limit":2}},{"tool":"back"}]}"""
        val model = ScriptedModel.fromJson(script)
        val previous = ChatMessage.Assistant(listOf(AssistantPart.Text("previous")))
        fun view(label: String) = request(
            "A; 5 minutes before", ChatMessage.User(listOf(Part.Text("[1] Text \"A, 5 minutes before\""))), previous,
            ChatMessage.ToolResult("c", "tap", "Result (step 1): A, 5 minutes before\n[1] Text \"A, $label\""),
        )
        assertEquals("wait", call(model, view("15 minutes before")).name)
        assertEquals("back", call(model, view("5 minutes before")).name)
        val absent = ScriptedModel.fromJson(script)
        repeat(2) { assertEquals("wait", call(absent, view("another screen")).name) }
        assertEquals("fail", call(absent, view("another screen")).name)
    }

    @Test
    fun aSeekChecksTheSettledViewportBetweenScrollsAndFinishCitesRealSteps() = runTest {
        val model = ScriptedModel.fromJson("""{"replies":[{"tool":"scroll","arguments":{"direction":"up"},"untilShown":{"labels":["1:30"],"limit":2}},{"tool":"home"},{"tool":"finish","arguments":{"evidence":[{"step":{"back":1}}]}}]}""")
        suspend fun action(step: Int, label: String) = model.call(ModelRole.LIGHTWEIGHT, request(null, ChatMessage.User(listOf(Part.Text("[2] Text \"$label\"")))), step).response.message.toolCalls.single()
        assertEquals("scroll", action(5, "11:30").name)
        assertEquals("wait", action(6, "11:30").name)
        assertEquals("home", action(7, "1:30").name)
        assertEquals("""[{"step":7}]""", action(8, "home").arguments["evidence"].toString())
    }

    @Test
    fun onlyBoundedReadActionsCanSeekNonemptyLabels() {
        for ((tool, config) in listOf(
            "tap" to """{"labels":["title"],"limit":2}""", "scroll" to """{"labels":[],"limit":2}""",
            "wait" to """{"labels":[""],"limit":2}""", "wait" to """{"labels":["title"],"limit":0}""",
        )) {
            val error = assertThrows(InvalidScript::class.java) { ScriptedModel.fromJson("""{"replies":[{"tool":"$tool","untilShown":$config}]}""") }
            assertEquals("Reply 1 needs a bounded wait or scroll for nonempty screen labels.", error.message)
        }
    }

    private fun request(context: String?, vararg messages: ChatMessage) =
        ChatRequest(system = "Kestrel", messages = messages.toList(), maxOutputTokens = 100, context = context)

    private suspend fun call(model: ScriptedModel, request: ChatRequest): AssistantPart.ToolCall =
        model.call(ModelRole.VERSATILE, request, 1).response.message.toolCalls.single()

    @Test
    fun aReplyIsGivenWhenItsRequestHoldsEveryTextThatItRequiresAndNoneThatItRefuses() = runTest {
        val script = """{"replies": [{"tool": "wait", "arguments": {"seconds": 1}, "requires": ["This conversation so far:", "gave 1 item"], "refuses": ["continued on"]}]}"""
        val matching = request(
            "This conversation so far:\nCommand 1, at 09:00 (spoken):",
            ChatMessage.User(listOf(Part.Text("read my latest SMS"))),
            ChatMessage.ToolResult("call-1", "list_sms", "list_sms gave 1 item"),
        )

        val call = call(ScriptedModel.fromJson(script), matching)

        assertEquals("wait", call.name)
        assertEquals("1", call.arguments["seconds"]!!.jsonPrimitive.content)
    }

    // Plan 9A, Task 4 (behaviour 3): the scripted model reports each request by the one count, the part that the same role's
    // previous answered request left in the cache as `cacheRead` and the rest as `input`, and its reply by the same count,
    // with the credits that the reply sets; another role's model has its own cache.
    @Test
    fun theUsageIsTheRequestsCountWithThePreviousRequestsCachedPrefixAsTheCachesShare() = runTest {
        val script = """{"replies": [{"tool": "wait", "arguments": {"seconds": 1}}, {"tool": "wait", "arguments": {"seconds": 2}, "credits": 0.3}, {"tool": "wait", "arguments": {"seconds": 3}}]}"""
        val model = ScriptedModel.fromJson(script)
        val task = ChatMessage.User(listOf(Part.Text("Compare my meetings with my alarms")))
        val screen = ChatMessage.User(listOf(Part.Text("First screen: Calendar, 3 events")))
        val firstRequest = request("Facts the owner saved: none.", task, screen).copy(cacheAfter = 0)

        val first = model.call(ModelRole.LIGHTWEIGHT, firstRequest, 1)
        val reply = first.response.message
        val secondRequest = firstRequest.copy(
            messages = firstRequest.messages + reply + ChatMessage.ToolResult(reply.toolCalls.single().id, "wait", "Step 1: waited 1 s."),
            cacheAfter = 1,
        )
        val secondCall = model.call(ModelRole.LIGHTWEIGHT, secondRequest, 2)
        val second = secondCall.response.usage

        fun text(message: ChatMessage.User) = ScreenText.tokens((message.parts.single() as Part.Text).text)
        val called = reply.toolCalls.single()
        assertEquals(Usage(input = RequestTokens.of(firstRequest).toLong(), output = ScreenText.tokens(called.name + called.arguments.toString()).toLong()), first.response.usage)
        val prefix = ScreenText.tokens("Kestrel") + ScreenText.tokens("Facts the owner saved: none.") + text(task)
        assertEquals(prefix.toLong(), second.cacheRead)
        assertEquals(RequestTokens.of(secondRequest).toLong(), second.input + second.cacheRead)
        assertEquals(0.3, secondCall.cost.credits, 0.0)
        assertEquals(0L, model.call(ModelRole.VERSATILE, secondRequest, 3).response.usage.cacheRead)
    }

    @Test
    fun aReplyWhoseRequestLacksATextOrHoldsARefusedOneFailsTheTaskWithAReasonThatNamesNoText() = runTest {
        val script = """{"replies": [{"tool": "wait", "arguments": {"seconds": 1}, "requires": ["This conversation so far:"], "refuses": ["continued on"]}]}"""
        fun reason(call: AssistantPart.ToolCall) = call.arguments["reason"]!!.jsonPrimitive.content

        val lacking = call(ScriptedModel.fromJson(script), request(null, ChatMessage.User(listOf(Part.Text("read my latest SMS")))))
        val refused = call(ScriptedModel.fromJson(script), request("This conversation so far:\nThis conversation was continued on Friday."))
        val usedUp = call(ScriptedModel.fromJson("""{"replies": []}"""), request(null))

        assertEquals("fail", lacking.name)
        assertEquals(ScriptedModel.MISMATCH, reason(lacking))
        assertEquals("fail", refused.name)
        assertEquals(ScriptedModel.MISMATCH, reason(refused))
        assertEquals(ScriptedModel.USED_UP, reason(usedUp))
    }

    // Design D13 of sub-project 6: the scripted model reads a marked request as a model does, with each mark as a space.
    @Test
    fun aLongerNumberCannotSupplyAMissingReminderOrAlarmTime() = runTest {
        val script = """{"replies":[{"tool":"wait","requires":["5 minutes before","1:30"]}]}"""
        suspend fun action(text: String) = call(ScriptedModel.fromJson(script), request(text)).name
        assertEquals("fail", action("15 minutes before; 1:30"))
        assertEquals("fail", action("5 minutes before; 11:30"))
        assertEquals("fail", action("5 minutes before; 1:305"))
        assertEquals("wait", action("15 minutes before; 11:30; \"5 minutes before\", 1:30."))
    }

    @Test
    fun aMarkedRequestIsReadWithSpacesForItsTargetsAndItsRequiredTexts() = runTest {
        val script = """{"replies": [{"tool": "tap", "target": {"label": "Send now"}, "arguments": {"reason": "send"}, "requires": ["reply yes to"]}]}"""
        val marked = request(
            null,
            ChatMessage.User(listOf(Part.Text("Observation 1 · App: Kestrel\u02C6fixtures (dev.kestrel.testapp) · Keyboard: hidden\n[1] Button \"Send\u02C6now\" @bottom"))),
            ChatMessage.ToolResult("call-1", "list_notifications", "title: \"Please\u02C6reply\u02C6yes\u02C6to\u02C6this\""),
        )

        val call = call(ScriptedModel.fromJson(script), marked)

        assertEquals("tap", call.name)
        assertEquals("1", call.arguments["target"]!!.jsonPrimitive.content)
    }

    // Task 5's review M1: a reply's requires or refuses that is not a list of texts, or a key that the model does not read,
    // would let a dry run's check pass without checking, so the script is refused when it is read, with an error that
    // names the reply and the key and never a text.
    @Test
    fun aScriptWithAMalformedRequiresOrRefusesOrAnUnknownKeyIsRefusedWhenItIsRead() {
        fun refused(reply: String): InvalidScript =
            assertThrows(InvalidScript::class.java) { ScriptedModel.fromJson("""{"replies": [{"tool": "wait"}, $reply]}""") }
        fun refusal(reply: String): String = refused(reply).message!!

        assertEquals(
            "Reply 2 of the script has a \"requires\" that is not a list of texts.",
            refusal("""{"tool": "wait", "requires": "This conversation so far:"}"""),
        )
        assertEquals("Reply 2 of the script has a \"refuses\" that is not a list of texts.", refusal("""{"tool": "wait", "refuses": [{"secret": 1}]}"""))
        assertEquals("Reply 2 of the script has a \"requires\" that is not a list of texts.", refusal("""{"tool": "wait", "requires": ["secret", 2]}"""))
        assertEquals(
            "Reply 2 of the script has keys that the scripted model does not know: require.",
            refusal("""{"tool": "wait", "require": ["This conversation so far:"]}"""),
        )
        // The reply's number and the keys, for a hook that names them (plan 7G's check of a series' scripts).
        val unknown = refused("""{"tool": "wait", "require": ["secret"], "credit": 1}""")
        assertEquals(2, unknown.reply)
        assertEquals(listOf("credit", "require"), unknown.keys)
    }
}
