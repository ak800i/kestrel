package dev.kestrel.providers.copilot

import dev.kestrel.providers.catalog.InputKind
import dev.kestrel.providers.chat.RequestStyle
import dev.kestrel.providers.discovery.DiscoveredModel
import dev.kestrel.providers.http.ApiKeyAuth
import dev.kestrel.providers.http.KeyHeader
import dev.kestrel.providers.http.ProviderHttp
import dev.kestrel.providers.signin.SignInFixtures
import dev.kestrel.providers.signin.SignInFixtures.catalog
import dev.kestrel.providers.signin.SignInFixtures.fixture
import dev.kestrel.providers.testing.RedirectingCalls
import kotlinx.coroutines.runBlocking
import mockwebserver3.MockWebServer
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test

/** Copilot's model list, its filters and the style per model (design D12; research r27 §5 and §7). */
class CopilotModelsTest {
    private val server = MockWebServer()
    private lateinit var calls: RedirectingCalls
    private lateinit var http: ProviderHttp

    @Before
    fun start() {
        server.start()
        calls = RedirectingCalls(server)
        http = ProviderHttp(calls)
    }

    @After
    fun stop() {
        server.close()
    }

    @Test
    fun theListKeepsTheVisibleChatModelsThatStreamWithTheirStylesAndCapabilities() = runBlocking {
        server.enqueue(fixture(200, "copilot/models.json"))
        val runtime = catalog.overrides.copilot.runtimeHeaders

        val models = CopilotModels(http, "https://api.individual.githubcopilot.com/".toHttpUrl(), ApiKeyAuth("test-github-token", KeyHeader.BEARER), runtime).list()

        assertEquals(listOf("gpt-6-luna", "gpt-6.1-terra", "claude-haiku-5.5", "gemini-3.8-flash"), models.map { it.id })
        assertEquals(
            DiscoveredModel(
                "gpt-6-luna", "GPT-6 Luna", setOf(InputKind.TEXT, InputKind.IMAGE), reasoning = true, reasoningEfforts = listOf("low", "medium", "high"),
                contextWindow = 400_000, maxTokens = 128_000, promptLimit = 272_000, tools = true, streaming = true, style = RequestStyle.RESPONSES,
                copilotPath = "/responses",
            ),
            models[0],
        )
        // A model whose limits name no prompt limit has none.
        assertEquals(null, models[2].promptLimit)
        assertEquals(RequestStyle.RESPONSES, models[1].style)
        assertEquals(RequestStyle.ANTHROPIC, models[2].style)
        assertEquals(RequestStyle.CHAT_COMPLETIONS, models[3].style)
        assertEquals("/v1/responses/", models[1].copilotPath)
        assertEquals("https://api.individual.githubcopilot.com/models", calls.requests.single().toString())
        val sent = server.takeRequest()
        for ((name, value) in runtime) assertEquals(name, value, sent.headers[name])
        assertEquals("Bearer test-github-token", sent.headers["Authorization"])
    }

    @Test
    fun aModelListedTwiceIsShownOnceWithItsFirstRowAndAPolicyStateIsReadInAnyCase() = runBlocking {
        fun row(id: String, name: String, state: String) =
            """{"id": "$id", "name": "$name", "object": "model", "model_picker_enabled": true, "policy": {"state": "$state"}, "supported_endpoints":["/responses"],
                "capabilities": {"type": "chat", "supports": {"streaming": true, "tool_calls": true}}}"""
        val body = """{"data": [${row("gpt-6-luna", "First", "enabled")}, ${row("gpt-6-luna", "Second", "enabled")}, ${row("gpt-6-sol", "Off", "Disabled")}]}"""
        server.enqueue(SignInFixtures.json(200, body))

        val models = CopilotModels(http, "https://api.individual.githubcopilot.com/".toHttpUrl(), ApiKeyAuth("test-github-token", KeyHeader.BEARER), emptyMap()).list()

        assertEquals(listOf("gpt-6-luna" to "First"), models.map { it.id to it.name })
    }

    @Test
    fun theStyleIsThePreferredOneOrTheFirstThatTheModelLists() {
        fun styleFor(id: String, vendor: String?, vararg paths: String) = CopilotRoute.choose(id, vendor, paths.mapNotNull(CopilotRoute::at))?.style
        assertEquals(null, styleFor("claude-sonnet-5.5", null))
        assertEquals(RequestStyle.ANTHROPIC, styleFor("sonnet", "anthropic", "/v1/messages/"))
        assertEquals(RequestStyle.RESPONSES, styleFor("claude-x", null, "/responses"))
        assertEquals(RequestStyle.CHAT_COMPLETIONS, styleFor("gemini-4-argon", null, "/chat/completions", "/responses"))
        assertEquals(RequestStyle.CHAT_COMPLETIONS, styleFor("gpt-x", null, "/chat/completions"))
        assertEquals(null, styleFor("gpt-x", null, "/embeddings", "ws:/responses", "https://example.invalid/v1/messages"))
    }
}
