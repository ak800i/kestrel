package dev.kestrel.app.conversation.screen

import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import dev.kestrel.agent.goal.ItemState
import dev.kestrel.agent.guidance.GuidanceReference
import dev.kestrel.app.R
import dev.kestrel.app.clockForm
import dev.kestrel.app.conversation.OwnerCard
import dev.kestrel.app.conversation.markdown.MarkdownView
import dev.kestrel.app.customization.screen.CustomizationTexts
import dev.kestrel.app.customization.screen.DraftsWaiting
import dev.kestrel.app.customization.screen.OfferDraft
import dev.kestrel.app.customization.screen.SuggestionList
import dev.kestrel.app.goal.GoalTexts
import dev.kestrel.conversation.ConversationTexts
import dev.kestrel.conversation.model.CommandRecord
import dev.kestrel.conversation.model.InputChannel
import dev.kestrel.conversation.model.TaskOutcome
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.ZoneId
import java.util.Locale

/** The transcript's list, by which the device tests find and scroll it. */
internal const val TRANSCRIPT_TAG = "transcript"

/** An item's tag, by its key, by which the device tests find it. */
internal fun itemTag(key: String): String = "item-$key"

/** A block's Copy, by the block's key. */
internal fun copyTag(key: String): String = "copy-$key"

/** The open question's card while it stands below the list, by which the device tests find it. */
internal const val CARD_BELOW_TAG = "card-below"

/**
 * What the transcript's items do (plan 8B): expand or collapse a row by its key, copy a block's text, open a link that the
 * owner confirmed, load the page before or after the window, read a live screenshot's bytes, say which items are on the
 * screen ([shown], whose rows' details the cache keeps), read the wall clock from which a waiting row counts, open a
 * file of the owner's that a run used on the Customizations screen ([openReference]; plan 8C), and read and answer the
 * owner's suggestions on a turn's Suggestions card ([suggestions]; plan 8E).
 */
internal class TranscriptActions(
    val toggle: (String) -> Unit,
    val copy: (String) -> Unit,
    val openLink: (String) -> Unit,
    val nearStart: () -> Unit,
    val nearEnd: () -> Unit,
    val screenshot: (run: String, call: String) -> ByteArray?,
    val shown: (List<String>) -> Unit,
    val nowWall: () -> Long,
    val openReference: (GuidanceReference) -> Unit,
    val suggestions: TranscriptSuggestions = TranscriptSuggestions.NONE,
)

/**
 * What a transcript does outside its list (plan 8B): copy a block marked sensitive ([SensitiveClip]), open a web address
 * that the owner confirmed, read a live screenshot's bytes from the conversation, open a file of the owner's on the
 * Customizations screen (plan 8C), and read and answer the owner's suggestions (plan 8E).
 */
internal class TranscriptHost(
    val copy: (String) -> Unit,
    val openLink: (String) -> Unit,
    val screenshot: (run: String, call: String) -> ByteArray?,
    val openReference: (GuidanceReference) -> Unit,
    val suggestions: TranscriptSuggestions = TranscriptSuggestions.NONE,
)

/**
 * One conversation's transcript (spec 22.2.4; plan 8B): the items of [open]'s window of pages and cache of details, with
 * the conversation's [records], where it was continued and ended, and the open question's [card]. A question that waits
 * is always in sight while the screen is in front: it is the list's last item while the window holds the conversation's
 * end and that item is wholly on the screen, and it stands below the list whenever it is not: while the owner reads higher
 * up or older pages, while the keyboard covers the list's end, and while the first page loads. [live] for the open
 * conversation, whose runs may still work.
 */
@Composable
internal fun TranscriptPane(
    open: OpenTranscript?,
    records: List<CommandRecord>,
    continuedAtWall: Long?,
    endedAtWall: Long?,
    card: OwnerCard?,
    live: Boolean,
    zone: ZoneId,
    nowWall: () -> Long,
    host: TranscriptHost,
    cardRow: @Composable (OwnerCard) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier) {
        val listed = Modifier.weight(1f).fillMaxWidth()
        val inline = if (open == null) {
            val items = remember(card) { listOfNotNull(card?.let { TranscriptItem.Card(TranscriptItems.cardKey(it), it) }) }
            val actions = remember(host, nowWall) { TranscriptActions({}, host.copy, host.openLink, {}, {}, host.screenshot, {}, nowWall, host.openReference, host.suggestions) }
            TranscriptList(items, atConversationEnd = true, zone, actions, cardRow, listed)
        } else {
            OpenTranscriptList(open, records, continuedAtWall, endedAtWall, card, live, zone, nowWall, host, cardRow, listed)
        }
        if (card != null && !inline) Box(Modifier.testTag(CARD_BELOW_TAG)) { cardRow(card) }
    }
}

/**
 * The list of [open]'s items, which are built off the main thread, where an expanded block of 256 KB is cut into chunks
 * and the Markdown is parsed; the expanded keys are kept with `rememberSaveable`, at most [ExpandedKeys.MAX]. It tells the
 * cache which rows are on the screen, and returns whether the open card is wholly on the screen as its last item. A first
 * read that failed says so instead of "Loading…".
 */
@Composable
private fun OpenTranscriptList(
    open: OpenTranscript,
    records: List<CommandRecord>,
    continuedAtWall: Long?,
    endedAtWall: Long?,
    card: OwnerCard?,
    live: Boolean,
    zone: ZoneId,
    nowWall: () -> Long,
    host: TranscriptHost,
    cardRow: @Composable (OwnerCard) -> Unit,
    modifier: Modifier,
): Boolean {
    val window by open.pager.window.collectAsState()
    val held by open.cache.held.collectAsState()
    val form = LocalContext.current.clockForm
    var expanded by rememberSaveable(open.id.value, stateSaver = ExpandedKeys.Saver) { mutableStateOf(ExpandedKeys()) }
    val built by produceState<TranscriptPage?>(null, window, held, expanded, records, continuedAtWall, endedAtWall, card, live, zone, form) {
        val source = TranscriptSource(
            window.events, window.atStart, window.atEnd, window.runs, records, window.firstEventCommand, continuedAtWall, endedAtWall,
            expanded.keys.toSet(), held.details, held.failed, card, live, zone, form, { run, call -> host.screenshot(run, call) != null }, open.markdown,
        )
        value = withContext(Dispatchers.Default) { TranscriptItems.of(source) }
    }
    val page = built
    val pageNow by rememberUpdatedState(page)
    val actions = remember(open, host, nowWall) {
        TranscriptActions(
            toggle = { key -> expanded = expanded.toggled(key) },
            copy = host.copy,
            openLink = host.openLink,
            nearStart = open.pager::nearStart,
            nearEnd = open.pager::nearEnd,
            screenshot = host.screenshot,
            shown = { keys -> pageNow?.let { open.cache.show(it.seqs(keys)) } },
            nowWall = nowWall,
            openReference = host.openReference,
            suggestions = host.suggestions,
        )
    }
    if (!window.loaded || page == null) {
        val words = if (window.failed) TranscriptWords.TRANSCRIPT_FAILED else TranscriptWords.LOADING
        Box(modifier, contentAlignment = Alignment.Center) { Text(words, style = MaterialTheme.typography.bodyMedium) }
        return false
    }
    return TranscriptList(page.items, window.atEnd, zone, actions, cardRow, modifier, full = window.full)
}

/**
 * The transcript's items in one lazy list (spec 22.2.4; plan 8B), each by its stable key, so that an item keeps its place
 * and its state while new items arrive and pages come and go. The list follows the newest item while the owner is at the
 * conversation's end ([atConversationEnd] for the items before these), never when a page after the window arrives: the
 * item that he was reading stays where it is. The owner's scroll near an edge of the window asks for one page there
 * ([EdgeWatch]; [full] when the window has no room for it beside the newest events), and a page that comes before the window keeps the item that he was reading in sight. The open card's
 * item draws the card only while it is wholly on the screen, and otherwise keeps its place empty, so that the list never
 * shows a cut card or two cards; the list returns whether it draws the card, and the pane puts the card below the list
 * when it does not. A link asks "Open <address> in your browser?" first, and only the owner's "Open" opens it (spec
 * 22.2.5); the address is never put in the saved state, so a rotation closes the question. Without items it says what the
 * screen is for.
 */
@Composable
internal fun TranscriptList(
    items: List<TranscriptItem>,
    atConversationEnd: Boolean,
    zone: ZoneId,
    actions: TranscriptActions,
    cardRow: @Composable (OwnerCard) -> Unit,
    modifier: Modifier = Modifier,
    full: Boolean = false,
): Boolean {
    val list = rememberLazyListState()
    var asking by remember { mutableStateOf<String?>(null) }
    val current by rememberUpdatedState(items)
    val acts by rememberUpdatedState(actions)
    val fullNow by rememberUpdatedState(full)
    // Whether the open card's item is wholly between the list's edges.
    val cardInView by remember {
        derivedStateOf {
            val info = list.layoutInfo
            info.visibleItemsInfo.any { TranscriptItems.isCardKey(it.key as String) && it.offset >= info.viewportStartOffset && it.offset + it.size <= info.viewportEndOffset }
        }
    }
    // Read in the layout before these items: whether the owner was at the list's end when they came, and whether those
    // items held the conversation's end, which only then the list follows.
    val atEnd by remember { derivedStateOf { list.layoutInfo.visibleItemsInfo.lastOrNull()?.let { it.index >= list.layoutInfo.totalItemsCount - 1 } ?: true } }
    val endBefore = remember { HeldFlag(atConversationEnd) }
    val following = atEnd && endBefore.value
    SideEffect { endBefore.value = atConversationEnd }
    val last = items.lastOrNull()?.key
    LaunchedEffect(last) { if (following && items.isNotEmpty()) list.scrollToItem(items.lastIndex) }
    // The rows on the screen, whose details the cache keeps (spec 22.2.4).
    LaunchedEffect(list) {
        snapshotFlow { list.layoutInfo.visibleItemsInfo.map { it.key as String } }.distinctUntilChanged().collect { acts.shown(it) }
    }
    val edges = remember { EdgeWatch() }
    var anchor by remember { mutableStateOf<ListAnchor?>(null) }
    LaunchedEffect(list) {
        snapshotFlow { ListView(list.firstVisibleItemIndex, list.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1, list.layoutInfo.totalItemsCount) to current }
            .distinctUntilChanged()
            .collect { (view, shown) ->
                // New items that the list has not laid out yet: their layout comes next.
                if (view.count != shown.size) return@collect
                when (edges.seen(view, edge(shown.firstOrNull(), TranscriptItems.EDGE_BEFORE), edge(shown.lastOrNull(), TranscriptItems.EDGE_AFTER), fullNow)) {
                    WindowEdge.START -> {
                        anchor = list.layoutInfo.visibleItemsInfo.firstOrNull { it.key != TranscriptItems.EDGE_BEFORE }
                            ?.let { ListAnchor(it.key as String, it.index, maxOf(0, -it.offset)) }
                        acts.nearStart()
                    }
                    WindowEdge.END -> acts.nearEnd()
                    null -> Unit
                }
            }
    }
    // A page came before the item that the owner was reading: that item stays where he saw it, so that the edge, which
    // keeps its key at the top, does not ask for the page before at once.
    LaunchedEffect(items) {
        val held = anchor ?: return@LaunchedEffect
        val index = items.indexOfFirst { it.key == held.key }
        if (index == held.index) return@LaunchedEffect
        anchor = null
        if (index > held.index) list.requestScrollToItem(index, held.offset)
    }
    if (items.isEmpty()) {
        Box(modifier, contentAlignment = Alignment.Center) {
            Text(stringResource(R.string.conversation_empty), style = MaterialTheme.typography.bodyMedium)
        }
    } else {
        val onLink: (String) -> Unit = remember { { address -> asking = address } }
        LazyColumn(modifier.testTag(TRANSCRIPT_TAG), state = list, verticalArrangement = Arrangement.spacedBy(8.dp)) {
            items(items.size, key = { items[it].key }, contentType = { items[it]::class }) { index ->
                Item(items[index], zone, actions, cardRow, onLink) { cardInView }
            }
        }
    }
    asking?.let { address ->
        LinkQuestion(
            address,
            onOpen = {
                asking = null
                actions.openLink(address)
            },
            onCancel = { asking = null },
        )
    }
    return items.isNotEmpty() && cardInView
}

// The window's event beside its edge [key], when [item] is that edge.
private fun edge(item: TranscriptItem?, key: String): Long? = (item as? TranscriptItem.Edge)?.takeIf { it.key == key }?.let { it.beside ?: 0L }

// A value that a composition reads and its SideEffect sets after each composition, which no recomposition follows.
private class HeldFlag(var value: Boolean)

// "18:04" or "6:04 PM": a command's time and a conversation's end.
@Composable
private fun timeOf(wall: Long, zone: ZoneId): String = LocalContext.current.clockForm.time(Instant.ofEpochMilli(wall).atZone(zone))

private const val TICK_MILLIS = 1_000L

// The item that the owner was reading when the list asked for the page before: its key, its index then, and how far it
// was scrolled past the list's top.
private class ListAnchor(val key: String, val index: Int, val offset: Int)

@Composable
private fun Item(
    item: TranscriptItem,
    zone: ZoneId,
    actions: TranscriptActions,
    cardRow: @Composable (OwnerCard) -> Unit,
    onLink: (String) -> Unit,
    cardInView: () -> Boolean,
) {
    val tagged = Modifier.fillMaxWidth().testTag(itemTag(item.key))
    val inside = tagged.padding(start = 16.dp)
    when (item) {
        is TranscriptItem.Edge -> Text(
            if (item.key == TranscriptItems.EDGE_BEFORE) TranscriptWords.EARLIER else TranscriptWords.LATER,
            tagged,
            style = MaterialTheme.typography.labelMedium,
        )
        is TranscriptItem.Continued ->
            Text(stringResource(R.string.conversation_continued, ConversationTexts.date(item.atWall, zone)), tagged, style = MaterialTheme.typography.labelLarge)
        is TranscriptItem.Ended -> Text(stringResource(R.string.conversation_ended, timeOf(item.atWall, zone)), tagged, style = MaterialTheme.typography.labelLarge)
        is TranscriptItem.OwnerWords -> OwnerWords(item, zone, tagged)
        is TranscriptItem.KestrelWords -> Box(tagged.kestrelSays()) { MarkdownView(item.words.blocks, onLink, Modifier.fillMaxWidth()) }
        is TranscriptItem.KestrelQuestion -> Column(tagged) {
            Text(stringResource(R.string.conversation_kestrel_asked), style = MaterialTheme.typography.labelMedium)
            Text(item.text, style = MaterialTheme.typography.bodyLarge)
        }
        is TranscriptItem.Answer -> AnswerView(item, onLink, tagged)
        is TranscriptItem.Outcome -> OutcomeLabel(item.outcome, tagged)
        is TranscriptItem.Note -> Text(item.text, tagged, style = MaterialTheme.typography.bodySmall)
        is TranscriptItem.LeftOut -> Text(stringResource(R.string.conversation_left_out, item.lines, item.data), tagged, style = MaterialTheme.typography.bodySmall)
        is TranscriptItem.Checklist -> Card(tagged) {
            Column(Modifier.padding(12.dp)) {
                Text(stringResource(R.string.conversation_checklist, item.done, item.rows.size), style = MaterialTheme.typography.titleSmall)
                for (row in item.rows) Text("${stringResource(stateLabel(row.state))} · ${row.text}", style = MaterialTheme.typography.bodyMedium)
            }
        }
        is TranscriptItem.RunHeading -> Text(item.text, tagged.semantics { heading() }, style = MaterialTheme.typography.labelLarge)
        is TranscriptItem.Notice -> Text(item.text, tagged, style = MaterialTheme.typography.bodySmall)
        is TranscriptItem.Row -> RowView(item, actions, tagged)
        is TranscriptItem.Decision -> Text(item.text, tagged, style = MaterialTheme.typography.labelMedium)
        is TranscriptItem.Block -> BlockTitle(item, actions.copy, inside)
        is TranscriptItem.Chunk -> Text(item.text, inside, fontFamily = if (item.mono) FontFamily.Monospace else null, style = MaterialTheme.typography.bodySmall)
        is TranscriptItem.ModelText -> MarkdownView(item.words.blocks, onLink, inside)
        is TranscriptItem.Detail -> Text(item.text, inside, style = MaterialTheme.typography.bodySmall)
        is TranscriptItem.Reference -> TextButton(onClick = { actions.openReference(item.reference) }, modifier = inside) {
            Text(TranscriptWords.reference(item.reference.path), style = MaterialTheme.typography.labelMedium)
        }
        is TranscriptItem.Screenshot -> ScreenshotView(item, actions.screenshot, inside)
        is TranscriptItem.Footer -> Text(item.text, tagged, style = MaterialTheme.typography.bodySmall)
        is TranscriptItem.Suggestions -> SuggestionsCard(item, actions.suggestions, tagged)
        is TranscriptItem.Card -> CardSlot(item.card, cardInView(), cardRow, tagged)
    }
}

// Spec 22.8.1 (plans 8E and 8H): a turn's suggestions that still wait, each with its kind's answers, or that all are
// answered, and each skill that a "Draft it" here staged, which waits on the Review tab that a tap opens. The card reads the
// owner's suggestions when it comes and on each of the screen's visits in front, so that an answer given elsewhere (the
// Review tab, the editor, the voice) shows here; TalkBack reads how many wait (spec 22.2.4).
@Composable
private fun SuggestionsCard(item: TranscriptItem.Suggestions, suggestions: TranscriptSuggestions, modifier: Modifier) {
    val visit = LocalScreenVisit.current
    LaunchedEffect(item.key, visit) { suggestions.read() }
    val all by suggestions.waiting.collectAsState()
    val drafts by suggestions.drafts.collectAsState()
    val waiting = all?.filter { it.id in item.ids }
    val drafted = item.ids.count { drafts[it] == OfferDraft.WAITS }
    Card(modifier.semantics { contentDescription = CustomizationTexts.suggestionsWaiting(waiting?.size ?: 0) }) {
        Column(Modifier.padding(12.dp)) {
            if (waiting != null) DraftsWaiting(drafted, suggestions.openReview)
            when {
                waiting == null -> Text(TranscriptWords.LOADING, style = MaterialTheme.typography.bodyMedium)
                waiting.isEmpty() -> Text(CustomizationTexts.SUGGESTIONS_DONE, style = MaterialTheme.typography.bodyMedium)
                else -> SuggestionList(waiting, suggestions.accept, suggestions.edit, suggestions.reject, suggestions.draft, drafts)
            }
        }
    }
}

// The open card's place at the list's end. The card is always measured there, so that its place has the card's own
// height and the list's layout, and with it whether the card is wholly on the screen, stays as it was; it is placed only
// while it is wholly on the screen ([shown]). Otherwise nothing of it is placed, so nothing of it is drawn, touched or
// read there, and the pane shows the card below the list: the card never stands in both places, also not in the frame in
// which its item first comes, before the list knows where the item is.
@Composable
private fun CardSlot(card: OwnerCard, shown: Boolean, cardRow: @Composable (OwnerCard) -> Unit, modifier: Modifier) {
    val placed = modifier
        .then(if (shown) Modifier else Modifier.clearAndSetSemantics {})
        .layout { measurable, constraints ->
            val placeable = measurable.measure(constraints)
            layout(placeable.width, placeable.height) { if (shown) placeable.place(0, 0) }
        }
    Box(placed) { cardRow(card) }
}

// Whose words follow, which the eye sees from their place, for TalkBack.
@Composable
private fun Modifier.kestrelSays(): Modifier {
    val speaker = stringResource(R.string.conversation_kestrel_said)
    return semantics { contentDescription = speaker }
}

// A task's answer stands out in a card under its outcome, so that an unverified result never looks done (spec 22.2.1); the
// newest one is read out when it comes.
@Composable
private fun AnswerView(answer: TranscriptItem.Answer, onLink: (String) -> Unit, modifier: Modifier) {
    val live = if (answer.newest) modifier.semantics { liveRegion = LiveRegionMode.Polite } else modifier
    if (answer.outcome == null) {
        Box(live.kestrelSays()) { MarkdownView(answer.words.blocks, onLink, Modifier.fillMaxWidth()) }
        return
    }
    val colors = MaterialTheme.colorScheme
    val container = if (answer.outcome == TaskOutcome.DONE) colors.secondaryContainer else colors.surfaceVariant
    Card(live, colors = CardDefaults.cardColors(containerColor = container)) {
        Column(Modifier.padding(12.dp)) {
            OutcomeLabel(answer.outcome, Modifier)
            MarkdownView(answer.words.blocks, onLink, Modifier.fillMaxWidth())
        }
    }
}

@Composable
private fun OutcomeLabel(outcome: TaskOutcome, modifier: Modifier) {
    val label = GoalTexts.outcome(outcome)
    val described = stringResource(R.string.conversation_kestrel_outcome, label)
    Text(
        label,
        modifier.semantics {
            contentDescription = described
            heading()
        },
        style = MaterialTheme.typography.titleSmall,
    )
}

// The owner's words on the right, with what they were, whether he typed or spoke them, and a command's time.
@Composable
private fun OwnerWords(line: TranscriptItem.OwnerWords, zone: ZoneId, modifier: Modifier) {
    val kind = when (line.kind) {
        OwnerLine.COMMAND -> null
        OwnerLine.ANSWER -> R.string.conversation_you_answered
        OwnerLine.STEERING -> R.string.conversation_you_added
        OwnerLine.TOO_LATE -> R.string.conversation_you_added_too_late
        OwnerLine.CONTINUE -> R.string.conversation_you_continued
    }
    val channel = line.channel?.let { if (it == InputChannel.TEXT) R.string.conversation_typed else R.string.conversation_spoken }
    val label = listOfNotNull(kind?.let { stringResource(it) }, channel?.let { stringResource(it) }, line.atWall?.let { timeOf(it, zone) }).joinToString(" · ")
    Column(modifier, horizontalAlignment = Alignment.End) {
        val described = stringResource(R.string.conversation_you_said, label)
        Text(label, Modifier.semantics { contentDescription = described }, style = MaterialTheme.typography.labelMedium)
        Card { Text(line.text, Modifier.padding(12.dp), style = MaterialTheme.typography.bodyLarge) }
    }
}

// A row: its status mark, its words with its number, time and cost, and whether it is open; a tap expands or collapses it,
// and TalkBack and Voice Access read its description (spec 22.2.4). A row that waits for its model counts its seconds
// here, from when its request was sent, so that only this row changes each second.
@Composable
private fun RowView(row: TranscriptItem.Row, actions: TranscriptActions, modifier: Modifier) {
    val text = row.waitingSince?.let { since -> waitingWords(row, since, actions.nowWall) } ?: words(row)
    Row(
        modifier
            .padding(start = if (row.nested) 16.dp else 0.dp)
            .clickable { actions.toggle(row.key) }
            .semantics(mergeDescendants = true) { contentDescription = row.description },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(mark(row.status), Modifier.padding(end = 8.dp), style = MaterialTheme.typography.bodyMedium)
        Text(text, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
        Text(if (row.expanded) "▾" else "▸", style = MaterialTheme.typography.bodyMedium)
    }
}

// "Waiting for the model · 4 s", counted on from [since] each second.
@Composable
private fun waitingWords(row: TranscriptItem.Row, since: Long, nowWall: () -> Long): String {
    val now by produceState(nowWall(), since) {
        while (true) {
            delay(TICK_MILLIS)
            value = nowWall()
        }
    }
    return words(row.copy(text = TranscriptWords.waiting((now - since).coerceAtLeast(0) / 1_000)))
}

// `4 · tapped "Send" (Button) → another screen · 2.1 s · 0.30 credits` (spec 22.2.1).
private fun words(row: TranscriptItem.Row): String = listOfNotNull(
    row.step?.toString(),
    row.text,
    row.seconds?.let { String.format(Locale.ROOT, "%.1f s", it) },
    row.cost,
).joinToString(" · ")

private fun mark(status: RowStatus?): String = when (status) {
    RowStatus.DONE -> "✓"
    RowStatus.FAILED -> "✗"
    RowStatus.REFUSED -> "⛔"
    RowStatus.NOT_RUN -> "–"
    RowStatus.INVALID -> "!"
    RowStatus.CANCELLED -> "⊘"
    RowStatus.RUNNING, RowStatus.WAITING -> "…"
    null -> "•"
}

// A block's title, with Copy, which the owner taps himself (spec 22.2.4).
@Composable
private fun BlockTitle(block: TranscriptItem.Block, onCopy: (String) -> Unit, modifier: Modifier) {
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        Text(block.title, Modifier.weight(1f), style = MaterialTheme.typography.labelLarge)
        block.copy?.let { text ->
            TextButton(onClick = { onCopy(text) }, modifier = Modifier.testTag(copyTag(block.key))) { Text(stringResource(R.string.transcript_copy)) }
        }
    }
}

// The screenshot that went to the model, from the same bytes, decoded off the main thread; nothing once the run is gone.
@Composable
private fun ScreenshotView(item: TranscriptItem.Screenshot, read: (String, String) -> ByteArray?, modifier: Modifier) {
    val image by produceState<ImageBitmap?>(null, item.key) {
        value = withContext(Dispatchers.Default) { read(item.run, item.call)?.let { BitmapFactory.decodeByteArray(it, 0, it.size)?.asImageBitmap() } }
    }
    image?.let { Image(it, stringResource(R.string.transcript_screenshot), modifier) }
}

// Spec 22.2.5: a link that came from a model could hide another address, so its tap asks first; the dialog is a window of
// its own, guarded as the screen's are.
@Composable
private fun LinkQuestion(address: String, onOpen: () -> Unit, onCancel: () -> Unit) {
    AlertDialog(
        onDismissRequest = onCancel,
        text = {
            GuardWindow()
            Text(stringResource(R.string.transcript_open_link, address))
        },
        confirmButton = { TextButton(onClick = onOpen) { Text(stringResource(R.string.transcript_open)) } },
        dismissButton = { TextButton(onClick = onCancel) { Text(stringResource(R.string.conversation_cancel)) } },
    )
}

private fun stateLabel(state: ItemState): Int = when (state) {
    ItemState.TODO -> R.string.conversation_item_todo
    ItemState.DOING -> R.string.conversation_item_doing
    ItemState.DONE -> R.string.conversation_item_done
    ItemState.SKIPPED -> R.string.conversation_item_skipped
    ItemState.FAILED -> R.string.conversation_item_failed
}
