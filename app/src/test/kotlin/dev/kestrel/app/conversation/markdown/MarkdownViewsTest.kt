package dev.kestrel.app.conversation.markdown

import org.junit.Assert.assertEquals
import org.junit.Test

/** How a block's spans are drawn as links (spec 22.2.5; plan 8B). */
class MarkdownViewsTest {
    // A link's words show the site that opens once after them, whatever marks they mix, also when the address dresses another
    // site up as its user name, or behind a backslash, which browsers read as a slash; words that are the site or the whole
    // address already need none.
    @Test
    fun aLinkShowsItsSiteOnceAfterAllOfItsWords() {
        val runs = linkRuns(
            listOf(
                Span("See "), Span("the", bold = true, link = "https://x.com"), Span(" menu", link = "https://x.com"), Span(" or "),
                Span("https://y.com", link = "https://y.com"), Span(", "), Span("y.com", link = "https://y.com/menu"), Span(", "),
                Span("your bank", link = "https://bank.example@evil.example/login"), Span(" or "), Span("this one", link = "https://evil.example\\@bank.example"),
            ),
        )

        assertEquals(listOf(null, "https://x.com", null, "https://y.com"), runs.take(4).map { it.link })
        assertEquals(listOf(1, 2, 1, 1), runs.take(4).map { it.spans.size })
        assertEquals(listOf(null, "x.com", null, null, null, null, null, "evil.example", null, "evil.example"), runs.map { it.site })
    }
}
