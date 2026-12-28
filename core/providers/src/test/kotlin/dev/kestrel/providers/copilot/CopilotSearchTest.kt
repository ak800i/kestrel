package dev.kestrel.providers.copilot

import dev.kestrel.providers.catalog.AuthMethod
import dev.kestrel.providers.catalog.ModelEntry
import dev.kestrel.providers.chat.ModelTarget
import dev.kestrel.providers.chat.RequestStyle
import dev.kestrel.providers.chat.Usage
import dev.kestrel.providers.discovery.DiscoveredModel
import dev.kestrel.providers.http.NoAuth
import dev.kestrel.providers.http.ProviderError
import dev.kestrel.providers.http.ProviderException
import dev.kestrel.providers.http.ProviderHttp
import dev.kestrel.providers.http.RequestMeta
import dev.kestrel.providers.profiles.Profile
import dev.kestrel.providers.profiles.ProfileModel
import dev.kestrel.providers.search.WebSearchAnswer
import dev.kestrel.providers.search.WebSearchFailure
import dev.kestrel.providers.search.WebSearchOutcome
import dev.kestrel.providers.search.WebSearchResult
import dev.kestrel.providers.signin.SignInFixtures.catalog
import dev.kestrel.providers.signin.SignInFixtures.read
import dev.kestrel.providers.testing.RedirectingCalls
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test

/** Copilot's hosted web search on `/responses`: what is sent, and which parts of the reply count as results. */
class CopilotSearchTest {
    private val server = MockWebServer()
    private lateinit var calls: RedirectingCalls
    private lateinit var http: ProviderHttp
    private val target = ModelTarget(
        "github-copilot", RequestStyle.RESPONSES, "https://api.individual.githubcopilot.com/".toHttpUrl(),
        ModelEntry("gpt-6-luna", "GPT-6 Luna", reasoning = true), auth = NoAuth,
        headers = CopilotHeaders.forRequests(mapOf("Copilot-Integration-Id" to "copilot-developer-cli")), requestPath = "/responses",
    )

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

    private fun search(reply: String): WebSearchAnswer {
        server.enqueue(MockResponse.Builder().addHeader("Content-Type", "text/event-stream").body(reply).build())
        return runBlocking { CopilotSearch(http, catalog) { emptyList() }.search("test \"query\"", target, RequestMeta(taskId = "test-task", agentStep = true)) }
    }

    private fun completed(output: String) =
        "data: {\"type\":\"response.completed\",\"response\":{\"status\":\"completed\",\"model\":\"gpt-6-luna\",\"output\":[$output]," +
            "\"usage\":{\"input_tokens\":300,\"output_tokens\":20}}}\n\n"

    private fun searched(sources: String, status: String = "completed") =
        """{"type":"web_search_call","status":"$status","action":{"type":"search","sources":[$sources]}}"""

    private fun message(text: String, annotations: String = "") =
        """{"type":"message","content":[{"type":"output_text","text":"$text","annotations":[$annotations]}]}"""

    @Test
    fun onlyTheSearchsOwnHttpsCitationsBecomeResultsEachPageOnceWithTheModelsLineAsItsSummary() {
        val answer = search(read("copilot/web-search.sse"))

        assertEquals(
            WebSearchOutcome.Found(
                listOf(
                    WebSearchResult("Page one", "https://one.example/page?id=7", "\uD83D\uDE02 The first page."),
                    WebSearchResult("Page two", "https://two.example/", "The second page."),
                ),
            ),
            answer.outcome,
        )
        assertEquals(Usage(input = 7_900, output = 200, cacheRead = 4_000, cacheWrite = 100, reasoning = 40), answer.usage)
    }

    @Test
    fun theQueryGoesOnlyIntoTheBodyBesideTheRequiredSearchTool() {
        search(read("copilot/web-search.sse"))

        assertEquals("https://api.individual.githubcopilot.com/responses", calls.requests.single().toString())
        val sent = server.takeRequest()
        assertEquals("copilot-developer-cli", sent.headers["Copilot-Integration-Id"])
        assertEquals("agent", sent.headers["x-initiator"])
        val body = Json.parseToJsonElement(sent.body!!.utf8()).jsonObject
        assertEquals("gpt-6-luna", body.getValue("model").jsonPrimitive.content)
        assertEquals("""[{"type":"web_search"}]""", body.getValue("tools").toString())
        assertEquals("required", body.getValue("tool_choice").jsonPrimitive.content)
        assertEquals("""["web_search_call.action.sources"]""", body.getValue("include").toString())
        assertEquals("""{"effort":"low"}""", body.getValue("reasoning").toString())
        assertEquals("false", body.getValue("store").toString())
        val (rules, query) = body.getValue("input").jsonArray.map { it.jsonObject }
        assertTrue("test \"query\"" !in rules.getValue("content").jsonPrimitive.content)
        assertEquals("user", query.getValue("role").jsonPrimitive.content)
        assertEquals("test \"query\"", query.getValue("content").jsonPrimitive.content)
    }

    @Test
    fun aReplyWithoutACompletedSearchIsAFailureThatStillCountsItsTokens() {
        val cited = message("From memory. (x)", """{"type":"url_citation","title":"T","url":"https://t.example/","start_index":13,"end_index":16}""")
        for (output in listOf(cited, searched("", status = "failed") + "," + cited)) {
            val answer = search(completed(output))

            assertEquals(WebSearchOutcome.Failed(WebSearchFailure.NOT_SEARCHED), answer.outcome)
            assertEquals(Usage(300, 20), answer.usage)
        }
    }

    @Test
    fun aSearchThatFoundPagesButCitesNoneIsUnreadableAndOneThatFoundNothingIsEmpty() {
        val found = searched("""{"type":"url","url":"https://a.example/"}""")

        assertEquals(WebSearchOutcome.Failed(WebSearchFailure.UNREADABLE), search(completed(found + "," + message("See https://a.example/"))).outcome)
        assertEquals(WebSearchOutcome.Found(emptyList()), search(completed(searched("") + "," + message("Nothing."))).outcome)
    }

    @Test
    fun atMostEightResultsAndAnOffsetOutsideTheTextGivesNoSummary() {
        val pages = (1..9).joinToString(",") { """{"type":"url_citation","title":"T$it","url":"https://p$it.example/","start_index":900,"end_index":950}""" }

        val found = search(completed(searched("") + "," + message("Short.", pages))).outcome as WebSearchOutcome.Found

        assertEquals((1..8).map { WebSearchResult("T$it", "https://p$it.example/", "") }, found.results)
    }

    @Test
    fun aFailedOrCutOffStreamThrowsItsError() {
        val failed = "data: {\"type\":\"response.failed\",\"response\":{\"status\":\"failed\",\"error\":{\"code\":\"rate_limit_exceeded\",\"message\":\"x\"}}}\n\n"
        for ((reply, error) in listOf(failed to ProviderError.RateLimited(null, "rate_limit_exceeded"), "data: {\"type\":\"response.created\"}\n\n" to ProviderError.Malformed)) {
            try {
                search(reply)
                fail("expected a ProviderException")
            } catch (e: ProviderException) {
                assertEquals(error, e.error)
            }
        }
    }

    private fun model(lightweight: String, vararg offered: DiscoveredModel, provider: String = "github-copilot"): ProfileModel? = runBlocking {
        val profile = Profile(
            "test-profile", "Test", provider, "github-copilot", AuthMethod.DEVICE_CODE, "test-credential",
            lightweight = ProfileModel(lightweight), versatile = ProfileModel("gpt-6.1-terra"),
        )
        CopilotSearch(http, catalog) { offered.toList() }.model(profile)
    }

    @Test
    fun theLightweightModelSearchesOnResponsesElseCopilotsDefaultLightweightModelThatDoes() {
        val luna = DiscoveredModel("gpt-6-luna", "GPT-6 Luna", copilotPath = "/responses")
        val terra = DiscoveredModel("gpt-6.1-terra", "GPT-6.1 Terra", copilotPath = "/responses")
        val haiku = DiscoveredModel("claude-haiku-5.5", "Claude Haiku 5.5", copilotPath = "/v1/messages")

        assertEquals("gpt-6.1-terra", model("gpt-6.1-terra", luna, terra)?.id)
        assertEquals("gpt-6-luna", model("claude-haiku-5.5", haiku, terra, luna)?.id)
        // The versatile model costs ten times as much, so it never searches in the lightweight model's place.
        assertNull(model("claude-haiku-5.5", haiku, terra))
        assertNull(model("gpt-6-luna", luna, provider = "openai"))
    }
}
