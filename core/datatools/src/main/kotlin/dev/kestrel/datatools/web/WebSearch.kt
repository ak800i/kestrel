package dev.kestrel.datatools.web

/**
 * The service that searches the web for `web_search` (D55). Kestrel has none yet, because a search may cost the owner
 * nothing extra (his decision of 2026-12-28).
 */
fun interface WebSearch {
    suspend fun search(query: String): SearchAnswer
}

/** One result, all of it the web's own text, with the [date] that the service gave for the page, if any. */
data class SearchResult(val title: String, val address: String, val snippet: String, val date: String? = null) {
    override fun toString(): String = "SearchResult(title=${title.length} chars, snippet=${snippet.length} chars)"
}

sealed interface SearchAnswer {
    data class Found(val results: List<SearchResult>) : SearchAnswer

    data class Failed(val failure: SearchFailure) : SearchAnswer
}

/** Why a search gave no answer, with its [sentence] for the model. */
enum class SearchFailure(val sentence: String) {
    /** The service cannot be reached, answered too late, or its answer cannot be read. */
    NO_ANSWER("the search service gave no answer; try once more, or open a search on the screen with open_url"),
    LIMIT("the search service takes no more searches for now; open a search on the screen with open_url"),
    REFUSED("the search service refused Kestrel; open a search on the screen with open_url"),
}
