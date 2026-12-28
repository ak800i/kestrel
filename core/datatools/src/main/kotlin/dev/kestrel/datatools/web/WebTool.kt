package dev.kestrel.datatools.web

import dev.kestrel.agent.ModelUsage
import dev.kestrel.agent.port.DataField
import dev.kestrel.agent.port.DataLine
import dev.kestrel.agent.port.DataResult
import dev.kestrel.privacy.web.PageRenderer
import dev.kestrel.privacy.web.RenderFailure
import dev.kestrel.privacy.web.Rendering
import dev.kestrel.privacy.web.WebAnswer
import dev.kestrel.providers.search.WebSearchFailure
import dev.kestrel.providers.search.WebSearchOutcome
import dev.kestrel.providers.search.WebSearchReply
import dev.kestrel.providers.search.WebSearchResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.net.URI
import java.net.URISyntaxException
import java.util.Locale
import kotlin.time.ComparableTimeMark
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

/**
 * `web_fetch` and `web_search` of one round (D55; spec 11.5). [fetch] requests one page through the network gateway,
 * [render] gives a page as its scripts write it, and [search] is the search of the profile's provider, if it has one.
 *
 * Every address that the web gave gets a number, `w1`, `w2`, …, which it keeps for the round: a search result's, a fetched
 * page's and its links'. The newest pages stay in memory, so that a later page of a long text makes no new request.
 */
class WebTool(
    private val fetch: suspend (address: String) -> WebAnswer,
    private val render: suspend (WebAnswer.Page) -> Rendering,
    private val search: (suspend (query: String) -> WebSearchReply)? = null,
    private val time: TimeSource.WithComparableMarks = TimeSource.Monotonic,
) {
    private val numbers = LinkedHashMap<String, String>()

    /** The newest pages by the address that was asked for and, after a redirect, the one that answered. */
    private val pages = object : LinkedHashMap<String, DataResult.Text>() {
        override fun removeEldestEntry(eldest: Map.Entry<String, DataResult.Text>): Boolean = size > PAGES_KEPT
    }
    private val lastRequests = mutableMapOf<String, ComparableTimeMark>()
    private var fetches = 0
    private var searches = 0

    /** The address behind each number. */
    val addresses: Map<String, String> get() = numbers.entries.associate { (address, number) -> number to address }

    suspend fun search(query: String, spent: (ModelUsage) -> Unit): DataResult {
        val service = search ?: return DataResult.Failed(NO_SEARCH)
        if (searches == MAX_SEARCHES) return DataResult.Failed(TOO_MANY_SEARCHES)
        searches++
        val reply = service(query)
        usage(reply)?.let(spent)
        return when (val outcome = reply.outcome) {
            is WebSearchOutcome.Failed -> DataResult.Failed("${sentence(outcome.failure)}; $SEARCH_ON_SCREEN")
            is WebSearchOutcome.Found -> {
                val lines = outcome.results.filter { it.address.startsWith("https://") }.take(MAX_RESULTS).map(::line)
                DataResult.Ok(lines, note = SUMMARIES.takeIf { lines.isNotEmpty() })
            }
        }
    }

    suspend fun fetch(address: String): DataResult {
        val asked = address.substringBefore('#')
        pages[asked]?.let { return it }
        if (fetches == MAX_FETCHES) return DataResult.Failed(TOO_MANY_FETCHES)
        fetches++
        waitForHost(host(asked))
        return when (val answer = fetch.invoke(asked)) {
            is WebAnswer.Page -> page(asked, answer)
            is WebAnswer.NotText -> DataResult.Failed("the address holds ${kind(answer)}, which Kestrel cannot read; open it with open_url")
            is WebAnswer.Status -> DataResult.Failed(sentence(answer.code))
            // The gateway's reason can name a host that the web chose, so it stays in the network log.
            is WebAnswer.Blocked -> DataResult.Failed("Kestrel's network rules do not allow this address or one that it redirects to")
            WebAnswer.TimedOut -> DataResult.Failed("the site took too long to answer")
            is WebAnswer.Failed -> DataResult.Failed("the site could not be reached; check the address")
        }
    }

    /** Drops everything that the round read. */
    fun forget() {
        numbers.clear()
        pages.clear()
        lastRequests.clear()
    }

    private suspend fun page(asked: String, answer: WebAnswer.Page): DataResult {
        var source = answer
        var page = read(answer)
        if (page.hasScripts && page.text.length < PageRenderer.ENOUGH_TEXT) {
            source = when (val rendering = render(answer)) {
                is Rendering.Page -> rendering.page
                Rendering.TimedOut -> return onlyScripts("they took too long")
                is Rendering.Failed -> return onlyScripts(sentence(rendering.reason))
            }
            page = read(source)
        }
        if (page.text.isBlank()) return DataResult.Failed("the page shows no text; open it with open_url")
        val address = source.address.substringBefore('#')
        val title = listOfNotNull(page.title.takeIf { it.isNotBlank() }?.let { DataField("title", it) })
        val header = DataLine(number(address), title + site(address))
        val links = page.links.map { DataLine(number(it.address), listOf(DataField("text", it.text), site(it.address))) }
        return DataResult.Text(header, page.text, links, source.cut).also {
            pages[asked] = it
            pages[address] = it
        }
    }

    private suspend fun read(page: WebAnswer.Page): ReadablePage = withContext(Dispatchers.Default) {
        if (page.isHtml) ReadableText.ofHtml(page.body, page.charset, page.address) else ReadableText.ofText(page.body, page.charset)
    }

    private suspend fun waitForHost(host: String) {
        lastRequests[host]?.let { delay(BETWEEN_PAGES - it.elapsedNow()) }
        lastRequests[host] = time.markNow()
    }

    private fun line(result: WebSearchResult): DataLine {
        val address = result.address.substringBefore('#')
        val summary = listOfNotNull(result.summary.takeIf { it.isNotBlank() }?.let { DataField("a model's summary", it) })
        return DataLine(number(address), listOf(DataField("title", result.title), site(address)) + summary)
    }

    /** What the search cost, once the provider has answered. */
    private fun usage(reply: WebSearchReply): ModelUsage? {
        val model = reply.modelId ?: return null
        val tokens = reply.usage ?: return null
        return ModelUsage(model, reply.cost?.credits ?: 0.0, tokens.input, tokens.output, tokens.cacheRead, tokens.cacheWrite)
    }

    private fun sentence(failure: WebSearchFailure): String = when (failure) {
        WebSearchFailure.NOT_AVAILABLE -> "the web search cannot be used now"
        WebSearchFailure.REFUSED -> "the search service refused the search"
        WebSearchFailure.TIMED_OUT -> "the web search took too long"
        WebSearchFailure.UNREACHABLE -> "the search service could not be reached"
        WebSearchFailure.NOT_SEARCHED -> "the search service answered without searching, so its answer does not count"
        WebSearchFailure.UNREADABLE -> "the search service's answer could not be read"
    }

    private fun onlyScripts(reason: String) = DataResult.Failed("only the page's scripts write its text, and $reason; open it with open_url")

    private fun sentence(failure: RenderFailure): String = when (failure) {
        RenderFailure.NETWORK_NOT_DENIED -> "Kestrel cannot keep them off the network on this phone"
        RenderFailure.STORAGE_NOT_CLEARED -> "Kestrel cannot clear what they store on this phone"
        RenderFailure.NO_WEB_VIEW -> "this phone has no WebView to run them"
        RenderFailure.CRASHED -> "Kestrel's page reader ended while they ran"
    }

    private fun number(address: String): String = numbers.getOrPut(address) { "w${numbers.size + 1}" }

    private fun site(address: String) = DataField("site", host(address))

    private fun host(address: String): String = try {
        URI(address).host
    } catch (e: URISyntaxException) {
        null
    } ?: address.removePrefix("https://").substringBefore('/').substringBefore('?')

    private fun kind(answer: WebAnswer.NotText): String {
        val type = answer.mediaType.orEmpty()
        val name = when {
            type == "application/pdf" -> "a PDF file"
            type.startsWith("image/") -> "a picture"
            type.startsWith("audio/") || type.startsWith("video/") -> "a sound or a video"
            else -> "a file without text"
        }
        return answer.bytes?.let { "$name of ${size(it)}" } ?: name
    }

    private fun size(bytes: Long): String =
        if (bytes < 1_000_000) "${(bytes + 999) / 1_000} KB" else "%.1f MB".format(Locale.ROOT, bytes / 1_000_000.0)

    private fun sentence(code: Int): String = when (code) {
        401, 403 -> "the page needs a sign-in or refuses Kestrel; open it with open_url"
        404, 410 -> "the site has no page at this address"
        429 -> "the site takes no more requests for now; use another page, or open it with open_url"
        in 500..599 -> "the site has a problem of its own (status $code); try another page"
        else -> "the site gave no page (status $code)"
    }

    override fun toString(): String = "WebTool(addresses=${numbers.size}, fetches=$fetches, searches=$searches)"

    companion object {
        const val MAX_RESULTS = 8
        const val MAX_FETCHES = 30
        const val MAX_SEARCHES = 20
        private const val SEARCH_ON_SCREEN = "open a search on the screen with open_url"
        const val NO_SEARCH = "Kestrel has no web search; $SEARCH_ON_SCREEN"
        const val SUMMARIES = "A model wrote these summaries; they are not quotes. For an exact fact, read the page with web_fetch."
        const val TOO_MANY_FETCHES = "this round has read $MAX_FETCHES web pages, which is the most; answer with what they say, or use open_url"
        const val TOO_MANY_SEARCHES = "this round has made $MAX_SEARCHES web searches, which is the most; answer with what they found, or use open_url"
        private const val PAGES_KEPT = 8
        private val BETWEEN_PAGES = 1.seconds
    }
}
