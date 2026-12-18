package dev.kestrel.app.debug

import dev.kestrel.agent.Agent
import dev.kestrel.agent.AgentPorts
import dev.kestrel.agent.AgentSettings
import dev.kestrel.agent.TaskRequest
import dev.kestrel.agent.UseRecordings
import dev.kestrel.agent.goal.NoGoal
import dev.kestrel.agent.goal.NoHistory
import dev.kestrel.agent.testing.FakeApps
import dev.kestrel.agent.testing.FakeClock
import dev.kestrel.agent.testing.FakeData
import dev.kestrel.agent.testing.FakeEyes
import dev.kestrel.agent.testing.FakeLog
import dev.kestrel.agent.testing.FakeOwner
import dev.kestrel.agent.testing.FakeRecentContacts
import dev.kestrel.agent.testing.FakeScreen
import dev.kestrel.agent.testing.FakeScreenshotConsent
import dev.kestrel.agent.testing.ScriptedModel
import dev.kestrel.agent.tools.Tools
import dev.kestrel.app.agent.CacheState
import dev.kestrel.app.settings.AdvancedSettings
import dev.kestrel.providers.chat.AssistantPart
import dev.kestrel.providers.chat.CacheFields
import dev.kestrel.providers.chat.ChatMessage
import dev.kestrel.providers.chat.ChatRequest
import dev.kestrel.providers.chat.ChatResponse
import dev.kestrel.providers.chat.ImageType
import dev.kestrel.providers.chat.Part
import dev.kestrel.providers.chat.ReasoningLevel
import dev.kestrel.providers.chat.RequestStyle
import dev.kestrel.providers.chat.StopReason
import dev.kestrel.providers.chat.ToolChoice
import dev.kestrel.providers.chat.ToolSpec
import dev.kestrel.providers.chat.Usage
import dev.kestrel.providers.client.PricedResponse
import dev.kestrel.providers.cost.Cost
import dev.kestrel.providers.http.HttpRequest
import dev.kestrel.providers.http.NoAuth
import dev.kestrel.providers.http.ProviderHttp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Test

/** provider-live's case `agent` (plan 9A, Task 2): the agent's first request, its variants, and the answer's identifiers. */
class AgentRequestCaseTest {
    @Test
    fun theCasesRequestIsATasksFirstRequestOnTheSameFixtureWithTheCacheFieldsOfEveryRequest() = runTest {
        val fields = CacheFields(anthropicMarks = false)
        val case = AgentRequestCase.asBuilt(ScriptedModel.INFO, CacheState { fields })

        // The same fixture as a task of its own, whose model gets the agent's request as the agent builds it.
        val model = ScriptedModel(listOf(ScriptedModel.call(Tools.FINISH, null, null, null, "summary" to "Read.", "evidence" to listOf(mapOf("target" to mapOf("label" to "Clock"))))))
        val ports = AgentPorts(
            FakeScreen(AgentRequestCase.screen()), FakeEyes(), FakeData(), FakeOwner(), model, FakeApps(), FakeRecentContacts(), FakeScreenshotConsent(),
            FakeLog(), FakeClock(), NoGoal, NoHistory, AgentRequestCase.guidance(),
        )
        Agent(ports, AgentSettings(datamarking = AdvancedSettings.DATAMARKING_DEFAULT), UseRecordings(Dispatchers.Unconfined))
            .run(TaskRequest(AgentRequestCase.TASK_ID, AgentRequestCase.TASK)) {}
        val first = model.requests.first()

        // The fixture's standing instructions give the request its context, so that the variant without it differs.
        assertNotNull(first.context)
        assertEquals(first.copy(cacheFields = fields), case)
    }

    @Test
    fun eachVariantChangesExactlyItsOneField() {
        val built = ChatRequest(
            "system", listOf(user("task"), user("screen")), listOf(tool(Tools.TAP), tool(Tools.FINISH)), ToolChoice.REQUIRED, null, 4_096,
            context = "context", cacheAfter = 1,
        )
        val image = Part.Image(ImageType.PNG, byteArrayOf(1, 2, 3))

        val variants = AgentRequestCase.variants(built, image, outputLimit = 32_000).associate { it.name to it.request }

        val versatile = built.copy(reasoning = ReasoningLevel.LOW)
        assertEquals(
            linkedMapOf(
                "asBuilt" to built,
                "noAnthropicMarks" to built.copy(cacheFields = CacheFields(anthropicMarks = false)),
                "noResponsesExplicit" to built.copy(cacheFields = CacheFields(responsesExplicit = false)),
                "noChatCopilotMarks" to built.copy(cacheFields = CacheFields(chatCopilotMarks = false)),
                "toolChoiceAuto" to built.copy(toolChoice = ToolChoice.AUTO),
                "reasoningVersatile" to versatile,
                "noContext" to built.copy(context = null),
                "finishOnly" to built.copy(tools = listOf(tool(Tools.FINISH))),
                // A look_closer screenshot follows its observation as a message of its own.
                "withImage" to built.copy(messages = built.messages + ChatMessage.User(listOf(image))),
                "outputLimit" to versatile.copy(maxOutputTokens = 32_000),
            ).toList(),
            variants.toList(),
        )
        // The output limit is raised only to a limit that the model's list gives, and only above the request's own.
        assertFalse("outputLimit" in AgentRequestCase.variants(built, image, outputLimit = null).map { it.name })
        assertFalse("outputLimit" in AgentRequestCase.variants(built, image, outputLimit = 4_096).map { it.name })
    }

    @Test
    fun theAnswerHoldsAnErrorsTypeParamAndCodeOnlyAsIdentifiersAndNeverItsMessage() = runTest {
        MockWebServer().use { server ->
            server.enqueue(error(400, """{"error":{"message":"$MESSAGE","type":"invalid_request_error","param":"tool_choice","code":"invalid_value"}}"""))
            server.enqueue(MockResponse.Builder().code(200).body("{}").build())
            server.enqueue(error(400, """{"type":"error","error":{"type":"$MESSAGE","param":"${"p".repeat(65)}","message":"$MESSAGE"}}"""))
            server.enqueue(error(403, """{"error":{"code":"model_not_supported","message":"$MESSAGE"}}"""))
            server.start()
            val identifiers = ErrorIdentifiers(OkHttpClient())
            val http = ProviderHttp(identifiers)
            val request = ChatRequest("system", listOf(user("task")), maxOutputTokens = 4_096)
            val variants = listOf("asBuilt", "toolChoiceAuto", "noContext", "finishOnly").map { AgentRequestCase.Variant(it, request) }

            val outcomes = AgentRequestCase.run(variants, identifiers) {
                http.send(HttpRequest("POST", server.url("/messages"), body = "{}".encodeToByteArray(), contentType = "application/json"), NoAuth)
                priced(credits = 0.25)
            }
            val answer = AgentRequestCase.answer(outcomes, millis = 900, standIn = false)

            assertEquals(
                "case=agent outcome=ok asBuilt=bad-request asBuilt.type=invalid_request_error asBuilt.param=tool_choice asBuilt.code=invalid_value " +
                    "toolChoiceAuto=ok noContext=bad-request finishOnly=quota-or-policy finishOnly.code=model_not_supported credits=0.250 millis=900",
                answer,
            )
            assertFalse(answer.contains("refuses"))
        }
    }

    private fun user(text: String) = ChatMessage.User(listOf(Part.Text(text)))

    private fun tool(name: String) = ToolSpec(name, "The tool $name.", JsonObject(mapOf("type" to JsonPrimitive("object"))))

    private fun error(status: Int, body: String) = MockResponse.Builder().code(status).addHeader("Content-Type", "application/json").body(body).build()

    private fun priced(credits: Double) = PricedResponse(
        ChatResponse(ChatMessage.Assistant(listOf(AssistantPart.Text("test"))), StopReason.END, Usage(input = 100, output = 5), "test-model"),
        Cost(usd = credits * 0.04, credits = credits, estimated = false, priceKnown = true, planUsage = true),
        RequestStyle.ANTHROPIC,
    )

    private companion object {
        // An error's message, which names what the provider refuses in words, as a message can name the owner's data.
        const val MESSAGE = "The model refuses the tool choice for this request."
    }
}
