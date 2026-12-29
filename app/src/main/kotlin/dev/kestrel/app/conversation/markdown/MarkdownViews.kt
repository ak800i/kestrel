package dev.kestrel.app.conversation.markdown

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withLink
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.kestrel.app.conversation.screen.ConversationLook

/**
 * The model's Markdown as Kestrel draws it (spec 22.2.5; plan 8B), with its own composables, in the conversation's type
 * scale ([ConversationLook]): paragraphs, emphasis, lists, quotes, inline code, code blocks and tables, none wider than the
 * page: what cannot wrap scrolls sideways inside its own block. A link shows its words and the site that it opens, and a tap
 * gives the address to [onLink], which asks the owner first; nothing here fetches or opens anything.
 */
@Composable
internal fun MarkdownView(blocks: List<Block>, onLink: (String) -> Unit, modifier: Modifier = Modifier) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(10.dp)) {
        blocks.forEachIndexed { index, block -> BlockView(block, onLink, first = index == 0) }
    }
}

@Composable
private fun BlockView(block: Block, onLink: (String) -> Unit, first: Boolean) {
    when (block) {
        is Block.Paragraph -> Text(annotated(block.spans, onLink), style = ConversationLook.text)
        // A heading stands nearer to what it heads than to what it follows.
        is Block.Heading -> Text(
            annotated(block.spans, onLink),
            Modifier.padding(top = if (first) 0.dp else 8.dp).semantics { heading() },
            style = if (block.level <= 2) ConversationLook.title.copy(fontSize = 18.sp) else ConversationLook.title,
        )
        is Block.Quote -> {
            val line = MaterialTheme.colorScheme.outlineVariant
            MarkdownView(
                block.blocks, onLink,
                Modifier.drawBehind { drawLine(line, Offset(1.5.dp.toPx(), 0f), Offset(1.5.dp.toPx(), size.height), strokeWidth = 3.dp.toPx()) }.padding(start = 14.dp),
            )
        }
        is Block.ListBlock -> Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            block.items.forEachIndexed { index, item ->
                Row {
                    Text(
                        if (block.ordered) "${block.start + index}." else "•",
                        Modifier.widthIn(min = if (block.ordered) 24.dp else 16.dp).padding(end = 6.dp),
                        style = ConversationLook.text,
                        color = ConversationLook.muted,
                    )
                    MarkdownView(item, onLink)
                }
            }
        }
        is Block.Code -> Text(
            block.text,
            Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceContainerHighest, RoundedCornerShape(8.dp))
                .horizontalScroll(rememberScrollState()).padding(12.dp),
            fontFamily = FontFamily.Monospace,
            style = ConversationLook.quiet,
        )
        is Block.Table -> TableView(block, onLink)
        Block.Rule -> HorizontalDivider()
    }
}

// A table's columns share the page's width evenly, so that each cell stands below its heading and wraps in its column; a
// table with more columns than the page holds at a readable width scrolls sideways.
@Composable
private fun TableView(table: Block.Table, onLink: (String) -> Unit) = BoxWithConstraints(Modifier.fillMaxWidth()) {
    val columns = maxOf(table.header.size, table.rows.maxOfOrNull { it.size } ?: 0).coerceAtLeast(1)
    val width = maxOf(maxWidth / columns, COLUMN * LocalDensity.current.fontScale)
    Column(Modifier.horizontalScroll(rememberScrollState())) {
        (listOf(table.header) + table.rows).forEachIndexed { index, row ->
            if (index > 0) HorizontalDivider(Modifier.width(width * columns))
            Row {
                for (cell in row) {
                    Text(
                        annotated(cell, onLink),
                        Modifier.width(width).padding(top = 8.dp, end = 12.dp, bottom = 8.dp),
                        color = if (index == 0) ConversationLook.muted else Color.Unspecified,
                        fontWeight = if (index == 0) FontWeight.Medium else null,
                        style = ConversationLook.quiet,
                    )
                }
            }
        }
    }
}

// The narrowest column that a word of usual length fits in, at the default font size.
private val COLUMN = 88.dp

/**
 * Neighbouring spans that share one [link], or that have none: a link's words, whatever marks they mix, are one tap that
 * opens [link], and they show the [site] that it opens once after them (spec 22.2.5). toString prints only lengths and counts.
 */
internal data class LinkRun(val link: String?, val spans: List<Span>) {
    /**
     * The site shown after the words, because the model could have hidden another one behind them, unless the words are that
     * site or the whole address already; the question after the tap shows the whole address.
     */
    val site: String? get() {
        val words = spans.joinToString("") { it.text }
        return link?.takeUnless { it == words }?.let(MarkdownBlocks::host)?.takeUnless { it == words }
    }

    override fun toString(): String = "LinkRun(link=${link?.length}, spans=${spans.size})"
}

internal fun linkRuns(spans: List<Span>): List<LinkRun> = spans.fold(mutableListOf()) { runs, span ->
    val last = runs.lastOrNull()
    if (last != null && last.link == span.link) runs[runs.lastIndex] = last.copy(spans = last.spans + span) else runs += LinkRun(span.link, listOf(span))
    runs
}

@Composable
private fun annotated(spans: List<Span>, onLink: (String) -> Unit): AnnotatedString {
    val colors = MaterialTheme.colorScheme
    return remember(spans, colors, onLink) { annotated(spans, colors, onLink) }
}

private fun annotated(spans: List<Span>, colors: ColorScheme, onLink: (String) -> Unit): AnnotatedString = buildAnnotatedString {
    for (run in linkRuns(spans)) {
        val link = run.link
        if (link == null) {
            run.spans.forEach { styled(it) }
        } else {
            withLink(LinkAnnotation.Clickable(link, TextLinkStyles(SpanStyle(colors.primary))) { onLink(link) }) {
                withStyle(SpanStyle(textDecoration = TextDecoration.Underline)) { run.spans.forEach { styled(it) } }
                withStyle(SpanStyle(colors.onSurfaceVariant)) { append(run.site?.let { " ($it)" }.orEmpty()) }
            }
        }
    }
}

private fun AnnotatedString.Builder.styled(span: Span) {
    val style = SpanStyle(
        fontWeight = if (span.bold) FontWeight.Bold else null,
        fontStyle = if (span.italic) FontStyle.Italic else null,
        fontFamily = if (span.code) FontFamily.Monospace else null,
    )
    withStyle(style) { append(span.text) }
}
