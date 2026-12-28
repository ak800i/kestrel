package dev.kestrel.datatools.web

import dev.kestrel.agent.port.DataField
import dev.kestrel.agent.port.DataLine
import dev.kestrel.agent.port.DataResult
import dev.kestrel.privacy.web.WebAnswer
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
 * [search] is the search service, if there is one, and [render] gives a page as its scripts write it, or null when it
 * cannot; without [render], a page that only its scripts write is left to the browser on the screen.
 *
 * Every address that the web gave gets a number, `w1`, `w2`, …, which it keeps for the round: a search result's, a fetched
 * page's and its links'. The newest pages stay in memory, so that a later page of a long text makes no new request.
 */
class WebTool(
    private val fetch: suspend (address: String) -> WebAnswer,
    private val search: WebSearch? = null,
    private val render: (suspend (WebAnswer.Page) -> WebAnswer.Page?)? = null,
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

    suspend fun search(query: String): DataResult {
        val service = search ?: return DataResult.Failed(NO_SEARCH)
        if (searches == MAX_SEARCHES) return DataResult.Failed(TOO_MANY_SEARCHES)
        searches++
        return when (val answer = service.search(query)) {
            is SearchAnswer.Failed -> DataResult.Failed(answer.failure.sentence)
            is SearchAnswer.Found -> DataResult.Ok(answer.results.filter { it.address.startsWith("https://") }.take(MAX_RESULTS).map(::line))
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
        if (page.hasScripts && page.text.length < ENOUGH_TEXT) {
            source = render?.invoke(answer) ?: return DataResult.Failed(ONLY_SCRIPTS)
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

    private fun line(result: SearchResult): DataLine {
        val address = result.address.substringBefore('#')
        val date = listOfNotNull(result.date?.let { DataField("date", it) })
        return DataLine(number(address), listOf(DataField("title", result.title), site(address), DataField("snippet", result.snippet)) + date)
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
        const val NO_SEARCH = "Kestrel has no web search; open a search on the screen with open_url"
        const val TOO_MANY_FETCHES = "this round has read $MAX_FETCHES web pages, which is the most; answer with what they say, or use open_url"
        const val TOO_MANY_SEARCHES = "this round has made $MAX_SEARCHES web searches, which is the most; answer with what they found, or use open_url"
        const val ONLY_SCRIPTS = "only the page's scripts write its text, which Kestrel cannot read here; open it with open_url"

        /** A page with scripts and fewer characters of text than this is one that its scripts write. */
        private const val ENOUGH_TEXT = 200
        private const val PAGES_KEPT = 8
        private val BETWEEN_PAGES = 1.seconds
    }
}
