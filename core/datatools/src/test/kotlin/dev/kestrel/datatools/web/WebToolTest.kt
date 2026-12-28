package dev.kestrel.datatools.web

import dev.kestrel.agent.port.DataField
import dev.kestrel.agent.port.DataLine
import dev.kestrel.agent.port.DataResult
import dev.kestrel.privacy.web.WebAnswer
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
    private var found: SearchAnswer = SearchAnswer.Found(emptyList())

    private fun TestScope.tool(render: (suspend (WebAnswer.Page) -> WebAnswer.Page?)? = null) = WebTool(
        fetch = { address -> answers.getOrElse(address) { page(address, "<p>Page</p>") }.also { requests += address } },
        search = { query -> found.also { searched += query } },
        render = render,
        time = testTimeSource,
    )

    private fun page(address: String, html: String, cut: Boolean = false) =
        WebAnswer.Page(address, isHtml = true, Charsets.UTF_8, "<html><head><title>Birds</title></head><body>$html</body></html>".toByteArray(), cut)

    private fun reason(result: DataResult) = (result as DataResult.Failed).reason

    @Test
    fun resultsPagesAndLinksShareTheNumbersOfTheirAddresses() = runTest {
        found = SearchAnswer.Found(
            listOf(
                SearchResult("Kestrels", "https://birds.example/a#top", "They hover.", "2026-01-02"),
                SearchResult("Not secure", "http://birds.example/b", "Left out."),
                SearchResult("Falcons", "https://falcons.example/", "They dive."),
            ),
        )
        answers["https://birds.example/a"] = page("https://birds.example/a", "<p>They hover.</p><a href=/c>More</a><a href=https://falcons.example/>Falcons</a>", cut = true)
        val tool = tool()

        val results = tool.search("kestrel hovering") as DataResult.Ok
        val text = tool.fetch("https://birds.example/a") as DataResult.Text

        assertEquals(listOf("kestrel hovering"), searched)
        assertEquals(
            listOf(
                DataLine("w1", listOf(DataField("title", "Kestrels"), DataField("site", "birds.example"), DataField("snippet", "They hover."), DataField("date", "2026-01-02"))),
                DataLine("w2", listOf(DataField("title", "Falcons"), DataField("site", "falcons.example"), DataField("snippet", "They dive."))),
            ),
            results.lines,
        )
        assertEquals(DataLine("w1", listOf(DataField("title", "Birds"), DataField("site", "birds.example"))), text.header)
        assertTrue(text.cut)
        assertEquals(listOf("w3", "w2"), text.items.map { it.fixed })
        assertEquals(mapOf("w1" to "https://birds.example/a", "w2" to "https://falcons.example/", "w3" to "https://birds.example/c"), tool.addresses)
    }

    @Test
    fun atMostEightResultsAreGiven() = runTest {
        found = SearchAnswer.Found((1..12).map { SearchResult("Title $it", "https://birds.example/$it", "") })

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
        for (failure in SearchFailure.entries) {
            found = SearchAnswer.Failed(failure)
            assertEquals(failure.sentence, reason(tool.search("kestrels")))
        }
    }

    @Test
    fun onlyAPageThatItsScriptsWriteIsRendered() = runTest {
        val scripts = "<script>write()</script>"
        val long = "<p>" + "They hover. ".repeat(20) + "</p>"
        answers["https://birds.example/short"] = page("https://birds.example/short", "<p>Loading</p>$scripts")
        answers["https://birds.example/plain"] = page("https://birds.example/plain", "<p>Loading</p>")
        answers["https://birds.example/long"] = page("https://birds.example/long", long + scripts)
        val rendered = mutableListOf<String>()
        var works = true
        val tool = tool(render = { page -> page(page.address, "<p>Written.</p>$scripts").takeIf { works }.also { rendered += page.address } })

        assertEquals("Written.", (tool.fetch("https://birds.example/short") as DataResult.Text).text)
        assertEquals("Loading", (tool.fetch("https://birds.example/plain") as DataResult.Text).text)
        assertTrue((tool.fetch("https://birds.example/long") as DataResult.Text).text.startsWith("They hover."))
        assertEquals(listOf("https://birds.example/short"), rendered)

        works = false
        answers["https://birds.example/other"] = page("https://birds.example/other", scripts)
        for (without in listOf(tool, tool())) {
            assertEquals("only the page's scripts write its text, which Kestrel cannot read here; open it with open_url", reason(without.fetch("https://birds.example/other")))
        }
    }

    @Test
    fun aForgottenRoundHasNoAddress() = runTest {
        val tool = tool()
        tool.fetch("https://birds.example/")

        tool.forget()

        assertTrue(tool.addresses.isEmpty())
    }
}
