package dev.kestrel.providers.copilot

import dev.kestrel.providers.catalog.Catalog
import dev.kestrel.providers.catalog.CatalogLoader
import dev.kestrel.providers.chat.ChatMessage
import dev.kestrel.providers.chat.ChatRequest
import dev.kestrel.providers.chat.ModelTarget
import dev.kestrel.providers.chat.Part
import dev.kestrel.providers.chat.ReasoningLevel
import dev.kestrel.providers.chat.RequestStyle
import dev.kestrel.providers.discovery.DiscoveredModel
import dev.kestrel.providers.http.ProviderHttp
import dev.kestrel.providers.http.RequestMeta
import dev.kestrel.providers.profiles.Profile
import dev.kestrel.providers.profiles.ProfileModel
import dev.kestrel.providers.search.WebSearch
import dev.kestrel.providers.search.WebSearchAnswer
import dev.kestrel.providers.search.WebSearchFailure
import dev.kestrel.providers.search.WebSearchOutcome
import dev.kestrel.providers.search.WebSearchResult
import dev.kestrel.providers.styles.ResponsesEvents
import dev.kestrel.providers.styles.Wire
import dev.kestrel.providers.styles.Wire.arr
import dev.kestrel.providers.styles.Wire.long
import dev.kestrel.providers.styles.Wire.obj
import dev.kestrel.providers.styles.Wire.objects
import dev.kestrel.providers.styles.Wire.str
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/**
 * Copilot's web search: OpenAI's hosted tool `web_search` in a request to a model on `/responses`. GitHub does not document
 * it for Copilot, so it may stop working; probes on 28 December 2026 found it with GPT-6 Luna. The tool returns no list of
 * results, so the model lists the pages, and only the search's own `url_citation` annotations count: an address that the
 * model merely wrote is never a result. A citation's offsets count Unicode code points.
 */
class CopilotSearch(
    private val http: ProviderHttp,
    private val catalog: Catalog,
    private val models: suspend (profileId: String) -> List<DiscoveredModel>,
) : WebSearch {
    /**
     * The profile's lightweight model when Copilot serves it on `/responses`, else the first of Copilot's default
     * lightweight models that it serves there.
     */
    override suspend fun model(profile: Profile): ProfileModel? {
        if (profile.providerId != CatalogLoader.COPILOT) return null
        val able = models(profile.id).filter { !it.refused && CopilotRoute.at(it.copilotPath)?.style == RequestStyle.RESPONSES }
        if (able.any { it.id == profile.lightweight.id }) return profile.lightweight
        return catalog.overrides.copilot.lightweight
            .firstNotNullOfOrNull { name -> able.firstOrNull { CatalogLoader.isNamed(name, it.id, it.name) } }
            ?.let { ProfileModel(it.id) }
    }

    override suspend fun search(query: String, target: ModelTarget, meta: RequestMeta): WebSearchAnswer {
        val request = ChatRequest(
            RULES, listOf(ChatMessage.User(listOf(Part.Text(query)))), reasoning = ReasoningLevel.LOW, maxOutputTokens = MAX_OUTPUT_TOKENS, meta = meta,
        )
        val events = ResponsesEvents(target)
        http.stream(Wire.post(target.endpoint("responses"), body(query, request, target), target, request, stream = true), target.auth) { event ->
            if (event.data.trim() != "[DONE]") events.event(Wire.parse(event.data), event.event)
        }
        val output = events.output()
        val said = output.filter { it.str("type") == "message" }.flatMap { it.arr("content").objects() }
        val usage = events.usage() ?: Wire.estimate(request, said.sumOf { it.str("text").orEmpty().length }, 0, target.model.reasoning)
        return WebSearchAnswer(outcome(output, said), usage)
    }

    private fun body(query: String, request: ChatRequest, target: ModelTarget): JsonObject = buildJsonObject {
        val compat = target.model.compat
        put("model", target.sentModelId)
        putJsonArray("input") {
            addJsonObject {
                put("role", "developer")
                put("content", request.system)
            }
            addJsonObject {
                put("role", "user")
                put("content", query)
            }
        }
        putJsonArray("tools") { addJsonObject { put("type", "web_search") } }
        put("tool_choice", "required")
        Wire.level(request, target.model, compat)?.let { Wire.effort(it, target.model, compat) }?.let { effort ->
            putJsonObject("reasoning") { put("effort", effort) }
        }
        putJsonArray("include") { add("web_search_call.action.sources") }
        put("max_output_tokens", request.maxOutputTokens)
        put("store", false)
        put("stream", true)
    }

    private fun outcome(output: List<JsonObject>, said: List<JsonObject>): WebSearchOutcome {
        val searches = output.filter { it.str("type") == "web_search_call" && it.str("status") == "completed" }
            .mapNotNull { it.obj("action") }.filter { it.str("type") == "search" }
        if (searches.isEmpty()) return WebSearchOutcome.Failed(WebSearchFailure.NOT_SEARCHED)
        val results = said.flatMap(::results).distinctBy { it.address }.take(MAX_RESULTS)
        val foundPages = searches.any { it.arr("sources").objects().isNotEmpty() }
        if (results.isEmpty() && foundPages) return WebSearchOutcome.Failed(WebSearchFailure.UNREADABLE)
        return WebSearchOutcome.Found(results)
    }

    private fun results(part: JsonObject): List<WebSearchResult> {
        val text = part.str("text").orEmpty()
        val citations = part.arr("annotations").objects().filter { it.str("type") == "url_citation" }
        val spans = citations.map { span(text, it) }
        return citations.zip(spans).mapNotNull { (citation, span) ->
            val title = citation.str("title")?.trim().orEmpty()
            val address = address(citation.str("url"))
            if (title.isEmpty() || address == null) null else WebSearchResult(title, address, summary(text, span, spans))
        }
    }

    /** An `https` address without the tracking field that OpenAI adds to each citation. */
    private fun address(url: String?): String? {
        val page = url?.toHttpUrlOrNull()?.takeIf { it.isHttps } ?: return null
        return if (page.queryParameter("utm_source") == "openai") page.newBuilder().removeAllQueryParameters("utm_source").build().toString() else page.toString()
    }

    /** The characters of [text] that [citation] covers; none when its offsets do not fit the text. */
    private fun span(text: String, citation: JsonObject): IntRange {
        val from = citation.long("start_index") ?: return IntRange.EMPTY
        val to = citation.long("end_index") ?: return IntRange.EMPTY
        if (from < 0 || from >= to || to > text.codePointCount(0, text.length)) return IntRange.EMPTY
        return text.offsetByCodePoints(0, from.toInt()) until text.offsetByCodePoints(0, to.toInt())
    }

    /** The line that holds the citation at [span], without the line's citations. */
    private fun summary(text: String, span: IntRange, spans: List<IntRange>): String {
        if (span.isEmpty()) return ""
        val from = text.lastIndexOf('\n', span.first) + 1
        val to = text.indexOf('\n', span.last).let { if (it < 0) text.length else it }
        return (from until to).filter { at -> spans.none { at in it } }.joinToString("") { text[it].toString() }.trim()
    }

    private companion object {
        const val MAX_RESULTS = 8
        const val MAX_OUTPUT_TOKENS = 3_000
        const val RULES = "You write the result list of a search engine. Another program opens the pages that you list, so it needs a choice of pages, " +
            "not an answer. Search the web for the user's query. Then list the $MAX_RESULTS most relevant different pages that the search found, also when " +
            "one page already answers the query. Write one line for each page: one plain sentence that says what that page tells about the query, " +
            "followed by the citation of that page. Write nothing else: no heading, no numbering and no closing line."
    }
}
