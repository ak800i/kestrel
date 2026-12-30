package dev.kestrel.app.conversation.screen

import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.kestrel.app.R
import dev.kestrel.app.conversation.markdown.MarkdownView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/**
 * One item of a task's work (spec 22.2.1), which shows only while the owner has the work's row open: along a thin line that
 * runs from the row down to the last of them, so that the eye sees what belongs to it.
 */
@Composable
internal fun WorkItem(item: TranscriptItem, actions: TranscriptActions, onLink: (String) -> Unit, modifier: Modifier) {
    val line = MaterialTheme.colorScheme.outlineVariant
    val within = modifier.drawBehind { drawLine(line, Offset(LINE_AT.toPx(), 0f), Offset(LINE_AT.toPx(), size.height), 1.5.dp.toPx()) }.padding(start = 24.dp)
    val inside = within.padding(start = 28.dp)
    when (item) {
        is TranscriptItem.Row -> StepRow(item, actions, within)
        is TranscriptItem.RunHeading -> Text(item.text, within.padding(vertical = 8.dp).semantics { heading() }, style = ConversationLook.small, color = ConversationLook.muted)
        is TranscriptItem.Moment -> Text(item.text, inside.padding(vertical = 8.dp), style = ConversationLook.quiet, color = ConversationLook.muted)
        is TranscriptItem.Checklist -> ChecklistView(item, inside.padding(vertical = 8.dp))
        is TranscriptItem.Footer -> Text(item.text, inside.padding(vertical = 8.dp), style = ConversationLook.small, color = ConversationLook.muted)
        is TranscriptItem.Block -> BlockTitle(item, actions.copy, inside)
        is TranscriptItem.Chunk -> ChunkText(item, inside)
        is TranscriptItem.ModelText -> MarkdownView(item.words.blocks, onLink, inside)
        is TranscriptItem.Detail -> Text(item.text, inside.padding(vertical = 4.dp), style = ConversationLook.small, color = ConversationLook.muted)
        is TranscriptItem.Reference -> TextButton(onClick = { actions.openReference(item.reference) }, modifier = inside) {
            Text(TranscriptWords.reference(item.reference.path), Modifier.weight(1f), style = ConversationLook.small)
        }
        is TranscriptItem.Screenshot -> ScreenshotView(item, actions.screenshot, inside)
        else -> error("Not an item of a task's work: $item")
    }
}

/**
 * What Kestrel did there, in brief and quietly, on one line with how the task stands where the stretch has its state, a
 * heading, which is said by its icon and its words, never by the colour alone; a tap opens the steps right under it.
 */
@Composable
internal fun WorkRow(work: TranscriptItem.Work, onToggle: (String) -> Unit, modifier: Modifier) {
    val opens = if (work.text == null) modifier else modifier.clickable(role = Role.Button) { onToggle(work.key) }
    val described = opens.heightIn(min = 48.dp).semantics(mergeDescendants = true) {
        contentDescription = work.description
        if (work.state != null) heading()
    }
    Row(described, Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
        val color = work.state?.let { stateColor(it) } ?: ConversationLook.muted
        when (work.state) {
            null -> Unit
            TaskState.WORKING -> CircularProgressIndicator(Modifier.padding(2.dp).size(16.dp), color, strokeWidth = 2.dp)
            else -> Glyph(stateGlyph(work.state), tint = color)
        }
        val words = buildAnnotatedString {
            work.state?.let { withStyle(SpanStyle(color, fontWeight = FontWeight.Medium)) { append(it.words) } }
            work.text?.let { append(if (work.state == null) it else " · $it") }
        }
        Text(words, Modifier.weight(1f, fill = false), style = ConversationLook.quiet, color = ConversationLook.muted)
        if (work.text != null) Glyph(if (work.expanded) Glyphs.UP else Glyphs.DOWN, tint = ConversationLook.muted)
    }
}

@Composable
internal fun stateColor(state: TaskState): Color = when (state) {
    TaskState.WORKING, TaskState.WAITING_FOR_YOU, TaskState.PAUSED, TaskState.DONE -> MaterialTheme.colorScheme.primary
    TaskState.NOT_CHECKED -> MaterialTheme.colorScheme.tertiary
    TaskState.COULD_NOT -> MaterialTheme.colorScheme.error
    TaskState.STOPPED, TaskState.ANSWERED -> ConversationLook.muted
}

internal fun stateGlyph(state: TaskState): ImageVector = when (state) {
    TaskState.WORKING, TaskState.DONE -> Glyphs.CHECK
    TaskState.WAITING_FOR_YOU, TaskState.ANSWERED -> Glyphs.BUBBLE
    TaskState.PAUSED -> Glyphs.PAUSE
    TaskState.NOT_CHECKED -> Glyphs.DOUBT
    TaskState.COULD_NOT -> Glyphs.CROSS
    TaskState.STOPPED -> Glyphs.STOP
}

/** Closes a stretch's open steps from their end, so that the owner never scrolls back over them to do it. */
@Composable
internal fun WorkEndRow(modifier: Modifier, onClose: () -> Unit) = Box(modifier) {
    TextButton(onClick = onClose) {
        Glyph(Glyphs.UP, Modifier.padding(end = 4.dp), size = 18.sp)
        Text(stringResource(R.string.transcript_close_work))
    }
}

private val LINE_AT = 9.dp

private const val TICK_MILLIS = 1_000L

// A step: its icon, what it did and, as quietly, that it did not work; a tap opens its details, which hold its number, time
// and cost. TalkBack and Voice Access read its description (spec 22.2.4). A row that waits for its model counts its seconds
// here, from when its request was sent, so that only this row changes each second.
@Composable
private fun StepRow(row: TranscriptItem.Row, actions: TranscriptActions, modifier: Modifier) {
    val text = row.waitingSince?.let { since -> waitingWords(since, actions.nowWall) } ?: row.text
    Row(
        modifier
            .clickable(role = Role.Button) { actions.toggle(row.key) }
            .padding(start = if (row.nested) 28.dp else 0.dp)
            .heightIn(min = 48.dp)
            .semantics(mergeDescendants = true) { contentDescription = row.description },
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Glyph(Glyphs.of(row.icon), tint = ConversationLook.muted)
        Text(listOfNotNull(text, row.failed).joinToString(" · "), Modifier.weight(1f), style = ConversationLook.quiet, color = ConversationLook.muted)
        Glyph(if (row.expanded) Glyphs.UP else Glyphs.DOWN, tint = MaterialTheme.colorScheme.outline)
    }
}

// "Thinking about the next step · 4 s", counted on from [since] each second.
@Composable
private fun waitingWords(since: Long, nowWall: () -> Long): String {
    val now by produceState(nowWall(), since) {
        while (true) {
            delay(TICK_MILLIS)
            value = nowWall()
        }
    }
    return TranscriptWords.waiting((now - since).coerceAtLeast(0) / 1_000)
}

// A block's title, with Copy, which the owner taps himself (spec 22.2.4).
@Composable
private fun BlockTitle(block: TranscriptItem.Block, onCopy: (String) -> Unit, modifier: Modifier) {
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        Text(block.title, Modifier.weight(1f), style = ConversationLook.small)
        block.copy?.let { text ->
            TextButton(onClick = { onCopy(text) }, modifier = Modifier.testTag(copyTag(block.key))) { Text(stringResource(R.string.transcript_copy)) }
        }
    }
}

// The chunks of one block touch each other, so that they read as one.
@Composable
private fun ChunkText(chunk: TranscriptItem.Chunk, modifier: Modifier) = StoredText(chunk.text, modifier, chunk.mono)

/** A piece of a stored text as it is, such as what was sent to the model, on this screen and on the activity log's page. */
@Composable
internal fun StoredText(text: String, modifier: Modifier, mono: Boolean = false) = Text(
    text,
    modifier.background(MaterialTheme.colorScheme.surfaceContainer).fillMaxWidth().padding(horizontal = 8.dp, vertical = 2.dp),
    fontFamily = if (mono) FontFamily.Monospace else null,
    style = ConversationLook.small,
)

// The screenshot that went to the model, from the same bytes, decoded off the main thread; nothing once the run is gone.
@Composable
private fun ScreenshotView(item: TranscriptItem.Screenshot, read: (String, String) -> ByteArray?, modifier: Modifier) {
    val image by produceState<ImageBitmap?>(null, item.key) {
        value = withContext(Dispatchers.Default) { read(item.run, item.call)?.let { BitmapFactory.decodeByteArray(it, 0, it.size)?.asImageBitmap() } }
    }
    image?.let { Image(it, stringResource(R.string.transcript_screenshot), modifier) }
}
