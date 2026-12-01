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

    // Spec 22.2.5: speech reads the same text with the Markdown's marks removed, a link by its words, a list by its lines.
    @Test
    fun plainTextIsTheWordsWithoutTheMarks() {
        assertEquals("Done. See the menu.\n1. Open Viber\n2. Send it", MarkdownBlocks.plain("**Done.** See [the menu](https://example.com/menu).\n\n1. Open Viber\n2. Send it"))
        assertEquals("*not italic* and 2 * 3", MarkdownBlocks.plain("\\*not italic\\* and 2 * 3"))
        assertEquals("", MarkdownBlocks.plain(""))
    }
}
