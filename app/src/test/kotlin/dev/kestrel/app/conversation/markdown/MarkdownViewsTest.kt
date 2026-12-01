package dev.kestrel.app.conversation.markdown

import org.junit.Assert.assertEquals
import org.junit.Test

/** How a block's spans are drawn as links (spec 22.2.5; plan 8B). */
class MarkdownViewsTest {
    // A link's words show its address once after them, whatever marks they mix, and the address shown is the one that opens.
    @Test
    fun aLinkShowsItsAddressOnceAfterAllOfItsWords() {
        val runs = linkRuns(
            listOf(
                Span("See "), Span("the", bold = true, link = "https://x.com"), Span(" menu", link = "https://x.com"), Span(" or "),
                Span("https://y.com", link = "https://y.com"),
            ),
        )

        assertEquals(listOf(null, "https://x.com", null, "https://y.com"), runs.map { it.link })
        assertEquals(listOf(1, 2, 1, 1), runs.map { it.spans.size })
        assertEquals(listOf(null, "https://x.com", null, null), runs.map { it.target })
    }
}
