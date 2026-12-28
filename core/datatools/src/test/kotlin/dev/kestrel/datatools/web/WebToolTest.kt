package dev.kestrel.datatools.web

import dev.kestrel.agent.ModelUsage
import dev.kestrel.agent.port.DataField
import dev.kestrel.agent.port.DataLine
import dev.kestrel.agent.port.DataResult
import dev.kestrel.privacy.web.RenderFailure
import dev.kestrel.privacy.web.Rendering
import dev.kestrel.privacy.web.WebAnswer
import dev.kestrel.providers.chat.Usage
import dev.kestrel.providers.cost.Cost
import dev.kestrel.providers.search.WebSearchFailure
import dev.kestrel.providers.search.WebSearchOutcome
import dev.kestrel.providers.search.WebSearchReply
import dev.kestrel.providers.search.WebSearchResult
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.testTimeSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class WebToolTest {
    private val requests = mutableListOf<String>()
    private val answers = mutableMapOf<String, WebAnswer>()
    private val searched = mutableListOf<String>()
    private var found = WebSearchReply(WebSearchOutcome.Found(emptyList()))
    private val spent = mutableListOf<ModelUsage>()

    private fun TestScope.tool(render: suspend (WebAnswer.Page) -> Rendering = { error("no page is rendered") }) = WebTool(
        fetch = { address -> answers.getOrElse(address) { page(address, "<p>Page</p>") }.also { requests += address } },
        render = render,
        search = { query -> found.also { searched += query } },
        time = testTimeSource,
    )

    private suspend fun WebTool.search(query: String) = search(query, spent::add)

    private fun found(vararg results: WebSearchResult) = WebSearchReply(WebSearchOutcome.Found(results.toList()))

    private fun page(address: String, html: String, cut: Boolean = false) =
        WebAnswer.Page(address, "text/html", Charsets.UTF_8, "<html><head><title>Birds</title></head><body>$html</body></html>".toByteArray(), cut)

    private fun reason(result: DataResult) = (result as DataResult.Failed).reason

    @Test
    fun resultsPagesAndLinksShareTheNumbersOfTheirAddresses() = runTest {
        found = found(
            WebSearchResult("Kestrels", "https://birds.example/a#top", "It tells how they hover."),
            WebSearchResult("Not secure", "http://birds.example/b", "Left out."),
            WebSearchResult("Falcons", "https://falcons.example/", ""),
        )
        answers["https://birds.example/a"] = page("https://birds.example/a", "<p>They hover.</p><a href=/c>More</a><a href=https://falcons.example/>Falcons</a>", cut = true)
        val tool = tool()

        val results = tool.search("kestrel hovering") as DataResult.Ok
        val text = tool.fetch("https://birds.example/a") as DataResult.Text

        assertEquals(listOf("kestrel hovering"), searched)
        assertEquals(
            listOf(
                DataLine("w1", listOf(DataField("title", "Kestrels"), DataField("site", "birds.example"), DataField("a model's summary", "It tells how they hover."))),
                DataLine("w2", listOf(DataField("title", "Falcons"), DataField("site", "falcons.example"))),
            ),
            results.lines,
        )
        assertEquals("A model wrote these summaries; they are not quotes. For an exact fact, read the page with web_fetch.", results.note)
        assertEquals(DataLine("w1", listOf(DataField("title", "Birds"), DataField("site", "birds.example"))), text.header)
        assertTrue(text.cut)
        assertEquals(listOf("w3", "w2"), text.items.map { it.fixed })
        assertEquals(mapOf("w1" to "https://birds.example/a", "w2" to "https://falcons.example/", "w3" to "https://birds.example/c"), tool.addresses)
    }

    @Test
    fun atMostEightResultsAreGiven() = runTest {
        found = found(*Array(12) { WebSearchResult("Title $it", "https://birds.example/$it", "") })

        assertEquals(8, (tool().search("kestrels") as DataResult.Ok).lines.size)
    }

    @Test
    fun anotherPageOfTheSameTextMakesNoSecondRequestAlsoAfterARedirect() = runTest {
        answers["https://birds.example/old"] = page("https://birds.example/new", "<p>They hover.</p>")
        val tool = tool()

        val first = tool.fetch("https://birds.example/old") as DataResult.Text

        assertEquals("https://birds.example/new", tool.addresses[first.header.fixed])
        assertEquals(first, tool.fetch("https://birds.example/old"))
        assertEquals(first, tool.fetch("https://birds.example/new#part"))
        assertEquals(listOf("https://birds.example/old"), requests)
    }

    @Test
    fun twoPagesOfOneHostAreASecondApartAndThoseOfTwoHostsAreNot() = runTest {
        val tool = tool()

        tool.fetch("https://birds.example/1")
        tool.fetch("https://falcons.example/1")
        assertEquals(0, currentTime)
        tool.fetch("https://birds.example/2")
        assertEquals(1_000, currentTime)
        testScheduler.advanceTimeBy(5_000)
        tool.fetch("https://birds.example/3")
        assertEquals(6_000, currentTime)
    }

    @Test
    fun aRoundEndsItsFetchesAndSearchesAtTheirLimitsAndStillGivesAPageThatItHas() = runTest {
        val tool = tool()
        repeat(WebTool.MAX_FETCHES) { assertTrue(tool.fetch("https://birds$it.example/") is DataResult.Text) }
        repeat(WebTool.MAX_SEARCHES) { assertTrue(tool.search("bird $it") is DataResult.Ok) }

        assertEquals("this round has read 30 web pages, which is the most; answer with what they say, or use open_url", reason(tool.fetch("https://birds.example/")))
        assertEquals("this round has made 20 web searches, which is the most; answer with what they found, or use open_url", reason(tool.search("one more")))
        assertTrue(tool.fetch("https://birds29.example/") is DataResult.Text)
        assertEquals(30, requests.size)
        assertEquals(20, searched.size)
    }

    @Test
    fun eachAnswerWithoutAPageHasItsSentence() = runTest {
        val signIn = "the page needs a sign-in or refuses Kestrel; open it with open_url"
        val sentences = listOf(
            WebAnswer.Status(401) to signIn,
            WebAnswer.Status(403) to signIn,
            WebAnswer.Status(404) to "the site has no page at this address",
            WebAnswer.Status(429) to "the site takes no more requests for now; use another page, or open it with open_url",
            WebAnswer.Status(503) to "the site has a problem of its own (status 503); try another page",
            WebAnswer.Status(418) to "the site gave no page (status 418)",
            WebAnswer.NotText("application/pdf", 1_250_000) to "the address holds a PDF file of 1.3 MB, which Kestrel cannot read; open it with open_url",
            WebAnswer.NotText("image/png", 1) to "the address holds a picture of 1 KB, which Kestrel cannot read; open it with open_url",
            WebAnswer.NotText("ignore/all-rules", null) to "the address holds a file without text, which Kestrel cannot read; open it with open_url",
            WebAnswer.Blocked("evil.example is not a public host") to "Kestrel's network rules do not allow this address or one that it redirects to",
            WebAnswer.TimedOut to "the site took too long to answer",
            WebAnswer.Failed("UnknownHostException") to "the site could not be reached; check the address",
            page("https://birds.example/", "<img src=a.png>") to "the page shows no text; open it with open_url",
        )
        val tool = tool()

        for ((index, case) in sentences.withIndex()) {
            answers["https://birds.example/$index"] = case.first
            assertEquals(case.second, reason(tool.fetch("https://birds.example/$index")))
        }
        assertTrue(tool.addresses.isEmpty())
    }

    @Test
    fun eachFailedSearchHasItsSentenceAndTheScreenAsTheWayOn() = runTest {
        val tool = tool()
        val sentences = WebSearchFailure.entries.map { failure ->
            found = WebSearchReply(WebSearchOutcome.Failed(failure))
            reason(tool.search("kestrels"))
        }

        assertEquals(WebSearchFailure.entries.size, sentences.toSet().size)
        assertTrue(sentences.all { it.endsWith("; open a search on the screen with open_url") })
        assertEquals("the web search took too long; open a search on the screen with open_url", sentences[WebSearchFailure.TIMED_OUT.ordinal])
        assertTrue(spent.isEmpty())
    }

    @Test
    fun whatASearchCostIsToldWheneverTheProviderAnswered() = runTest {
        val tool = tool()
        val cost = Cost(credits = 0.1, usd = 0.001, priceKnown = true, estimated = false, planUsage = false)
        found = WebSearchReply(WebSearchOutcome.Failed(WebSearchFailure.NOT_SEARCHED), "luna", Usage(900, 80, cacheRead = 20), cost)

        tool.search("kestrels")

        assertEquals(listOf(ModelUsage("luna", 0.1, 900, 80, 20, 0)), spent)
    }

    @Test
    fun onlyAPageThatItsScriptsWriteIsRendered() = runTest {
        val scripts = "<script>write()</script>"
        val long = "<p>" + "They hover. ".repeat(20) + "</p>"
        answers["https://birds.example/short"] = page("https://birds.example/short", "<p>Loading</p>$scripts")
        answers["https://birds.example/plain"] = page("https://birds.example/plain", "<p>Loading</p>")
        answers["https://birds.example/long"] = page("https://birds.example/long", long + scripts)
        val rendered = mutableListOf<String>()
        val tool = tool(render = { page -> Rendering.Page(page(page.address, "<p>Written.</p>$scripts", cut = true)).also { rendered += page.address } })

        val written = tool.fetch("https://birds.example/short") as DataResult.Text
        assertEquals("Written.", written.text)
        assertTrue(written.cut)
        assertEquals("Loading", (tool.fetch("https://birds.example/plain") as DataResult.Text).text)
        assertTrue((tool.fetch("https://birds.example/long") as DataResult.Text).text.startsWith("They hover."))
        assertEquals(listOf("https://birds.example/short"), rendered)
    }

    @Test
    fun eachPageThatCannotBeRenderedHasItsSentence() = runTest {
        answers["https://birds.example/"] = page("https://birds.example/", "<script>write()</script>")
        val failures = listOf(Rendering.TimedOut) + RenderFailure.entries.map { Rendering.Failed(it) }

        val sentences = failures.map { failure -> reason(tool(render = { failure }).fetch("https://birds.example/")) }

        assertEquals(failures.size, sentences.toSet().size)
        assertTrue(sentences.all { it.startsWith("only the page's scripts write its text, and ") && it.endsWith("; open it with open_url") })
        assertEquals("only the page's scripts write its text, and they took too long; open it with open_url", sentences.first())
    }

    @Test
    fun aForgottenRoundHasNoAddress() = runTest {
        val tool = tool()
        tool.fetch("https://birds.example/")

        tool.forget()

        assertTrue(tool.addresses.isEmpty())
    }
}
