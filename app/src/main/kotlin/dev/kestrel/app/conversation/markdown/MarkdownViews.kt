package dev.kestrel.app.conversation.markdown

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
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

/**
 * The model's Markdown as Kestrel draws it (spec 22.2.5; plan 8B), with its own composables: paragraphs, emphasis, lists,
 * quotes, inline code, code blocks and tables. A link shows its words and its target, and a tap gives the target to
 * [onLink], which asks the owner first; nothing here fetches or opens anything.
 */
@Composable
internal fun MarkdownView(blocks: List<Block>, onLink: (String) -> Unit, modifier: Modifier = Modifier) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        for (block in blocks) BlockView(block, onLink)
    }
}

@Composable
private fun BlockView(block: Block, onLink: (String) -> Unit) {
    when (block) {
        is Block.Paragraph -> Text(annotated(block.spans, onLink), style = MaterialTheme.typography.bodyLarge)
        is Block.Heading -> Text(
            annotated(block.spans, onLink),
            Modifier.semantics { heading() },
            style = if (block.level <= 2) MaterialTheme.typography.titleMedium else MaterialTheme.typography.titleSmall,
        )
        is Block.Quote -> {
            val line = MaterialTheme.colorScheme.outline
            MarkdownView(
                block.blocks, onLink,
                Modifier.drawBehind { drawLine(line, Offset(0f, 0f), Offset(0f, size.height), strokeWidth = 3.dp.toPx()) }.padding(start = 12.dp),
            )
        }
        is Block.ListBlock -> Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            block.items.forEachIndexed { index, item ->
                Row {
                    Text(if (block.ordered) "${block.start + index}." else "•", Modifier.padding(end = 8.dp), style = MaterialTheme.typography.bodyLarge)
                    MarkdownView(item, onLink)
                }
            }
        }
        is Block.Code -> Text(
            block.text,
            Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceVariant).horizontalScroll(rememberScrollState()).padding(8.dp),
            fontFamily = FontFamily.Monospace,
            style = MaterialTheme.typography.bodyMedium,
        )
        is Block.Table -> Column(Modifier.horizontalScroll(rememberScrollState())) {
            for ((index, row) in (listOf(block.header) + block.rows).withIndex()) {
                Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                    for (cell in row) {
                        Text(annotated(cell, onLink), style = if (index == 0) MaterialTheme.typography.labelLarge else MaterialTheme.typography.bodyMedium)
                    }
                }
            }
        }
        Block.Rule -> HorizontalDivider()
    }
}

// A link's words, then its target, which the model could have hidden behind other words (spec 22.2.5).
private fun annotated(spans: List<Span>, onLink: (String) -> Unit): AnnotatedString = buildAnnotatedString {
    for (span in spans) {
        val style = SpanStyle(
            fontWeight = if (span.bold) FontWeight.Bold else null,
            fontStyle = if (span.italic) FontStyle.Italic else null,
            fontFamily = if (span.code) FontFamily.Monospace else null,
        )
        val link = span.link
        if (link == null) {
            withStyle(style) { append(span.text) }
        } else {
            withLink(LinkAnnotation.Clickable(link, TextLinkStyles(SpanStyle(textDecoration = TextDecoration.Underline))) { onLink(link) }) {
                withStyle(style) { append(span.text) }
                if (span.text != link) append(" ($link)")
            }
        }
    }
}
