package dev.kestrel.app.conversation.screen

import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

/** The transcript's Markdown, parsed once per text (spec 22.2.5; review M3 of plan 8B). */
class MarkdownTextsTest {
    private val parsed = mutableListOf<String>()

    private fun texts(maxChars: Long = MarkdownTexts.MAX_CHARS) = MarkdownTexts(maxChars) { text ->
        parsed += text
        MarkdownText.of(text)
    }

    @Test
    fun aTextIsParsedOnceAndItsParseIsKept() {
        val markdown = texts()

        val first = markdown.of("**On it.**")
        val again = markdown.of("**On it.**")

        assertSame(first, again)
        assertEquals(listOf("**On it.**"), parsed)
    }

    // The least recently used texts go once the parsed texts pass their bound, and are parsed again when they come back.
    @Test
    fun theLeastRecentlyUsedTextsGoOnceTheBoundIsPassed() {
        val markdown = texts(maxChars = 10)

        markdown.of("12345")
        markdown.of("67890")
        markdown.of("12345")
        markdown.of("abcde")
        markdown.of("12345")
        markdown.of("67890")

        assertEquals(listOf("12345", "67890", "abcde", "67890"), parsed)
    }

    // Spec 13.5: its text form gives only counts.
    @Test
    fun itsTextFormGivesOnlyCounts() {
        val markdown = texts()
        markdown.of("Done.")

        assertEquals("MarkdownTexts(texts=1, chars=5)", markdown.toString())
    }
}
