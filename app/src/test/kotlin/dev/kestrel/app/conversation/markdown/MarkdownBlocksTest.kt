package dev.kestrel.app.conversation.markdown

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The model's Markdown as Kestrel draws it and speaks it (spec 22.2.5; plan 8B). */
class MarkdownBlocksTest {
    @Test
    fun aParagraphKeepsItsEmphasisStrongAndInlineCode() {
        val paragraph = MarkdownBlocks.parse("Mila wrote: **Ambar** at *8*, see `menu.pdf`.").single() as Block.Paragraph

        assertEquals(
            listOf(
                Span("Mila wrote: "), Span("Ambar", bold = true), Span(" at "), Span("8", italic = true), Span(", see "),
                Span("menu.pdf", code = true), Span("."),
            ),
            paragraph.spans,
        )
    }

    @Test
    fun listsAreOrderedFromTheirFirstNumberOrBulleted() {
        val blocks = MarkdownBlocks.parse("3. Open Viber\n4. Send it\n\n- Ana\n- Mila")

        val ordered = blocks[0] as Block.ListBlock
        val bullets = blocks[1] as Block.ListBlock
        assertEquals(true to 3, ordered.ordered to ordered.start)
        assertEquals(listOf("Open Viber", "Send it"), ordered.items.map { (it.single() as Block.Paragraph).spans.joinToString("") { span -> span.text } })
        assertFalse(bullets.ordered)
        assertEquals(2, bullets.items.size)
    }

    @Test
    fun headingsQuotesCodeBlocksAndRulesAreBlocksOfTheirOwn() {
        val blocks = MarkdownBlocks.parse("# Trip\n\n> Packed\n\n```\nval x = 1\nval y = 2\n```\n\n---")

        assertEquals(Block.Heading(1, listOf(Span("Trip"))), blocks[0])
        assertEquals(Block.Quote(listOf(Block.Paragraph(listOf(Span("Packed"))))), blocks[1])
        assertEquals(Block.Code("val x = 1\nval y = 2"), blocks[2])
        assertEquals(Block.Rule, blocks[3])
    }

    @Test
    fun aTableHasItsHeaderAndItsRowsByCell() {
        val table = MarkdownBlocks.parse("| Day | Place |\n|---|---|\n| Friday | Ambar |").single() as Block.Table

        assertEquals(listOf(listOf(Span("Day")), listOf(Span("Place"))), table.header)
        assertEquals(listOf(listOf(listOf(Span("Friday")), listOf(Span("Ambar")))), table.rows)
    }

    // Spec 22.2.5: only a web address is a link, which asks before it opens; an image draws only its words, and HTML stays
    // text, so that nothing is fetched.
    @Test
    fun onlyWebAddressesAreLinksAndNoImageOrHtmlIsDrawn() {
        fun spans(text: String) = (MarkdownBlocks.parse(text).single() as Block.Paragraph).spans

        assertEquals(listOf(Span("the menu", link = "https://example.com/menu")), spans("[the menu](https://example.com/menu)"))
        assertEquals(listOf(Span("https://example.com", link = "https://example.com")), spans("<https://example.com>"))
        assertTrue(spans("See https://example.com/a now").any { it.link == "https://example.com/a" })
        assertEquals(listOf(Span("call Ana")), spans("[call Ana](tel:+381601234567)"))
        assertEquals(listOf(Span("photo")), spans("![photo](https://example.com/p.png)"))
        assertTrue(spans("Hi <img src=\"https://example.com/p.png\"> there").joinToString("") { it.text }.contains("<img"))
        assertTrue(MarkdownBlocks.isWeb("https://example.com") && MarkdownBlocks.isWeb("http://example.com"))
        assertFalse(MarkdownBlocks.isWeb("intent://x#Intent;end") || MarkdownBlocks.isWeb("javascript:alert(1)"))
    }

    // Spec 22.2.5: a link opens only a well-formed web address with a host, written without any character that could hide
    // or reorder what the owner reads, so that the address that he is shown is the one that opens.
    @Test
    fun aWebAddressHasAHostAndNoHiddenCharacters() {
        assertTrue(MarkdownBlocks.isWeb("HTTPS://example.com/a?b=1#c") && MarkdownBlocks.isWeb("https://[::1]:8080/x"))
        assertFalse(MarkdownBlocks.isWeb("https:evil") || MarkdownBlocks.isWeb("https://") || MarkdownBlocks.isWeb("https://user@:80/x"))
        assertFalse(MarkdownBlocks.isWeb("https://good.example\u202Emoc.live") || MarkdownBlocks.isWeb("https://a\u200Bb.com"))
        assertFalse(MarkdownBlocks.isWeb("https://a.com/\u0085") || MarkdownBlocks.isWeb("https://a.com/a b") || MarkdownBlocks.isWeb("https://a.com/\uE000"))
        assertFalse(MarkdownBlocks.isWeb("https://a.com/\uD800"))
    }

    // A destination is decoded before it is judged: an escape or a reference cannot smuggle in another scheme or a hidden
    // character, and an address in angle brackets is a destination as CommonMark says.
    @Test
    fun aLinksTargetIsDecodedBeforeItIsJudged() {
        fun spans(text: String) = (MarkdownBlocks.parse(text).single() as Block.Paragraph).spans

        assertEquals(listOf(Span("x", link = "https://e.com/a_b")), spans("[x](https://e.com/a\\_b)"))
        assertEquals(listOf(Span("x")), spans("[x](&#106;avascript:alert(1))"))
        assertEquals(listOf(Span("x")), spans("[x](https://a&#x202E;b.com)"))
        assertEquals(listOf(Span("x", link = "https://a.b/c")), spans("[x](<https://a.b/c>)"))
        assertEquals(listOf(Span("x")), spans("[x](<https://a b>)"))
    }

    @Test
    fun escapesAndReferencesBecomeTheirCharacters() {
        assertEquals("a &lt; b © AB &bogus; \uFFFD \\a <b>", MarkdownBlocks.plain("a &amp;lt; b &copy; &#65;&#x42; &bogus; &#0; \\a <b>"))
        assertEquals("`&amp;`", MarkdownBlocks.plain("`` `&amp;` ``"))
    }

    // A reference link keeps its words, with or without a label of its own, and so does an image by reference.
    @Test
    fun referenceLinksKeepTheirWords() {
        assertEquals(listOf(Block.Paragraph(listOf(Span("foo")))), MarkdownBlocks.parse("[foo]\n\n[foo]: https://e.com"))
        assertEquals(listOf(Block.Paragraph(listOf(Span("the menu")))), MarkdownBlocks.parse("[the menu][m]\n\n[m]: https://e.com"))
        assertEquals("pic", MarkdownBlocks.plain("![pic]\n\n[pic]: https://e.com/p.png"))
    }

    // A line break starts the next line without its indent, and a soft break is one space.
    @Test
    fun lineBreaksLeaveNoStraySpaces() {
        assertEquals("a\nb", MarkdownBlocks.plain("a  \nb"))
        assertEquals("a\nb", MarkdownBlocks.plain("a\\\n   b"))
        assertEquals("a b", MarkdownBlocks.plain("a \n   b"))
    }

    // The model's text may nest quotes and lists thousands deep, which the parser accepts: Kestrel walks at most
    // MarkdownBlocks.MAX_DEPTH levels, and the rest is plain text, so that no depth can exhaust a thread's stack.
    @Test
    fun deepNestingIsCutToPlainText() {
        fun onSmallStack(work: () -> Unit) {
            var failure: Throwable? = null
            val thread = Thread(null, { try { work() } catch (e: Throwable) { failure = e } }, "small-stack", 256L * 1024)
            thread.start()
            thread.join()
            failure?.let { throw it }
        }
        fun depth(blocks: List<Block>): Int = blocks.maxOfOrNull { block ->
            when (block) {
                is Block.Quote -> 1 + depth(block.blocks)
                is Block.ListBlock -> 1 + block.items.maxOf(::depth)
                else -> 0
            }
        } ?: 0

        onSmallStack {
            val quotes = MarkdownBlocks.parse(">".repeat(5000) + " x")
            assertEquals(MarkdownBlocks.MAX_DEPTH, depth(quotes))
            assertEquals("x", MarkdownBlocks.plain(">".repeat(5000) + " x"))
            assertEquals(MarkdownBlocks.MAX_DEPTH, depth(MarkdownBlocks.parse("- ".repeat(3000) + "x")))
            assertEquals("x", MarkdownBlocks.plain("- ".repeat(3000) + "x"))
            assertTrue(MarkdownBlocks.plain("**".repeat(3000) + "x" + "**".repeat(3000)).contains("x"))
        }
    }

    // Spec 22.2.5: speech reads the same text with the Markdown's marks removed, a link by its words, a list by its lines.
    @Test
    fun plainTextIsTheWordsWithoutTheMarks() {
        assertEquals("Done. See the menu.\n1. Open Viber\n2. Send it", MarkdownBlocks.plain("**Done.** See [the menu](https://example.com/menu).\n\n1. Open Viber\n2. Send it"))
        assertEquals("*not italic* and 2 * 3", MarkdownBlocks.plain("\\*not italic\\* and 2 * 3"))
        assertEquals("", MarkdownBlocks.plain(""))
    }
}
