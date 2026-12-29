package dev.kestrel.app.conversation.screen

import androidx.activity.compose.BackHandler
import androidx.annotation.StringRes
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.kestrel.app.R
import dev.kestrel.app.clockForm
import dev.kestrel.conversation.model.ConversationId
import kotlinx.coroutines.delay
import java.time.Instant
import java.time.ZoneId

/** The list's search field, by which the device tests find it. */
internal const val PAST_SEARCH_TAG = "past-search"

/** The list's progress line while it reads its rows again, by which the device tests know that a read has ended. */
internal const val PAST_READING_TAG = "past-reading"

/** A row of the list, by which the device tests find a conversation's row. */
internal fun pastRowTag(id: ConversationId): String = "past-row-${id.value}"

/** What the owner does on the past conversations' pages; the screen's view model changes their state. */
internal class PastActions(
    val query: (String) -> Unit,
    val open: (ConversationId) -> Unit,
    val back: () -> Unit,
    val askDelete: (ConversationId) -> Unit,
    val dismissDelete: () -> Unit,
    val confirmDelete: () -> Unit,
    val continueConversation: (ConversationId) -> Unit,
)

/**
 * "Past conversations" (design 9.5 of sub-project 7), as [state] says: the list with its search field, or one
 * conversation's transcript, read-only, with "Continue this conversation" and Delete. Each deletion asks first, in a
 * dialog that drops a touch that passed through another app's window (design 12.2). Back goes from the transcript to the
 * list, and from the list back to the conversation. [openCard] draws the open question's card under each page's title, as
 * the conversation does, because the card desk gives the card to the screen while it is in front (review N6). A
 * transcript's page draws its events as the conversation screen does (plan 8B), from [page], which the screen's model
 * reads and keeps across configuration changes.
 */
@Composable
internal fun PastPages(
    state: PastPagesState,
    past: PastConversations,
    page: PastPage?,
    host: TranscriptHost,
    zone: ZoneId,
    nowWall: () -> Long,
    actions: PastActions,
    openCard: @Composable () -> Unit,
) {
    BackHandler(onBack = actions.back)

    val notice = when (state.notice) {
        PastNotice.OPEN_NOW -> R.string.past_open_now
        PastNotice.UNAVAILABLE -> R.string.past_unavailable
        PastNotice.DELETE_FAILED -> R.string.past_delete_failed
        null -> null
    }
    val shown = state.opened
    if (shown == null) {
        PastListPage(past, state, zone, nowWall, actions.query, notice, openCard, onOpen = actions.open, onDelete = actions.askDelete, onBack = actions.back)
    } else {
        PastTranscriptPage(
            page, host, zone, nowWall, notice, openCard,
            deletable = state.deletable(shown),
            onContinue = { actions.continueConversation(shown) },
            onDelete = { actions.askDelete(shown) },
            onBack = actions.back,
        )
    }
    if (state.deleting != null) {
        AlertDialog(
            onDismissRequest = actions.dismissDelete,
            text = {
                GuardWindow()
                Text(stringResource(R.string.past_delete_question))
            },
            confirmButton = { TextButton(onClick = actions.confirmDelete) { Text(stringResource(R.string.past_delete)) } },
            dismissButton = { TextButton(onClick = actions.dismissDelete) { Text(stringResource(R.string.past_cancel)) } },
        )
    }
}

/** What a page has read: nothing yet, or [Done.value]. */
private sealed interface Loaded<out T> {
    data object Waiting : Loaded<Nothing>

    data class Done<T>(val value: T) : Loaded<T>
}

// The list of [state]'s query, read again after each of its deletions and, while the owner types, once he stops for a
// moment, because each search ranks the whole index. It says "Loading past conversations…" until its first read ends; a
// later read keeps the rows that are shown, under a thin progress line and without their Delete, until its own rows come
// (review B-M3 and B-N2). A row whose deletion runs has no Delete either (review M1 of Task 11).
@Composable
private fun PastListPage(
    past: PastConversations,
    state: PastPagesState,
    zone: ZoneId,
    nowWall: () -> Long,
    onQuery: (String) -> Unit,
    @StringRes notice: Int?,
    openCard: @Composable () -> Unit,
    onOpen: (ConversationId) -> Unit,
    onDelete: (ConversationId) -> Unit,
    onBack: () -> Unit,
) {
    val query = state.query
    val wanted = ListRead(query, state.deletions)
    var rows by remember { mutableStateOf<Loaded<PastListing>>(Loaded.Waiting) }
    var read by remember { mutableStateOf<ListRead?>(null) }
    // Derived, not set by the read: the frame in which a deletion's count rises already shows the read as running.
    val reading = read != wanted
    LaunchedEffect(wanted) {
        if (wanted.query.isNotBlank()) delay(SEARCH_DELAY_MILLIS)
        rows = Loaded.Done(past.rows(wanted.query))
        read = wanted
    }
    Column(Modifier.fillMaxSize().safeDrawingPadding().padding(horizontal = 16.dp)) {
        TopRow(stringResource(R.string.past_title), onBack)
        openCard()
        SearchField(query, onQuery)
        notice?.let { Note(it) }
        val loaded = rows
        if (loaded is Loaded.Waiting) {
            Note(R.string.past_loading)
        } else if (loaded is Loaded.Done) {
            if (reading) LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 8.dp).testTag(PAST_READING_TAG))
            when (val listing = loaded.value) {
                PastListing.Unavailable -> Note(R.string.past_unavailable)
                PastListing.Failed -> Note(R.string.past_failed)
                is PastListing.Rows -> if (listing.rows.isEmpty()) {
                    Note(if (query.isBlank()) R.string.past_empty else R.string.past_none_found)
                } else {
                    LazyColumn(Modifier.weight(1f).fillMaxWidth().padding(top = 8.dp)) {
                        for (day in PastList.days(listing.rows, zone, nowWall())) {
                            item(key = "day ${day.rows.first().id.value}") { DayTitle(day.title) }
                            items(day.rows, key = { it.id.value }) { row -> PastRowCard(row, zone, deletable = !reading && state.deletable(row.id), onOpen, onDelete) }
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun DayTitle(title: String) = Text(
    title, Modifier.padding(top = 20.dp, bottom = 4.dp).semantics { heading() }, style = ConversationLook.quiet, color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Medium,
)

// A row's Delete waits while its deletion runs and while the list is read again (review B-N2 of plan 7F): a row that stays
// on the screen during the read may be one that the owner has just deleted.
@Composable
internal fun PastRowCard(row: PastRow, zone: ZoneId, deletable: Boolean, onOpen: (ConversationId) -> Unit, onDelete: (ConversationId) -> Unit) {
    Row(
        Modifier.fillMaxWidth().testTag(pastRowTag(row.id)).clickable(role = Role.Button) { onOpen(row.id) }.padding(vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(row.request, style = ConversationLook.text, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(
                "${LocalContext.current.clockForm.time(Instant.ofEpochMilli(row.atWall).atZone(zone))} · ${pluralStringResource(R.plurals.past_commands, row.commands, row.commands)}",
                style = ConversationLook.small,
                color = ConversationLook.muted,
            )
        }
        val delete = stringResource(R.string.past_delete)
        IconButton(onClick = { onDelete(row.id) }, Modifier.semantics { contentDescription = delete }, enabled = deletable) { Glyph(Glyphs.BIN) }
    }
    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
}

// A past conversation's page, as [page] says: its body is read, it is gone, or it is shown with its transcript.
@Composable
private fun PastTranscriptPage(
    page: PastPage?,
    host: TranscriptHost,
    zone: ZoneId,
    nowWall: () -> Long,
    @StringRes notice: Int?,
    openCard: @Composable () -> Unit,
    deletable: Boolean,
    onContinue: () -> Unit,
    onDelete: () -> Unit,
    onBack: () -> Unit,
) {
    val shown = page as? PastPage.Shown
    Column(Modifier.fillMaxSize().safeDrawingPadding().padding(horizontal = 16.dp)) {
        TopRow(shown?.transcript?.date ?: stringResource(R.string.past_title), onBack)
        openCard()
        notice?.let { Note(it) }
        when (page) {
            null, PastPage.Loading -> Note(R.string.past_loading)
            PastPage.Gone -> Note(R.string.past_gone)
            is PastPage.Shown -> {
                val transcript = page.transcript
                // The open card is under the page's title, so the transcript draws none; a past conversation runs nothing.
                TranscriptPane(
                    page.open, transcript.records, transcript.continuedAtWall, transcript.endedAtWall, card = null, live = false,
                    zone = zone, nowWall = nowWall, host = host, cardRow = {}, modifier = Modifier.weight(1f).fillMaxWidth(),
                )
                Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = onContinue) { Text(stringResource(R.string.past_continue)) }
                    OutlinedButton(onClick = onDelete, enabled = deletable) { Text(stringResource(R.string.past_delete)) }
                }
            }
        }
    }
}

@Composable
internal fun TopRow(title: String, onBack: () -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        val back = stringResource(R.string.past_back)
        IconButton(onClick = onBack, Modifier.offset(x = (-12).dp).semantics { contentDescription = back }) { Glyph(Glyphs.BACK) }
        Text(title, Modifier.weight(1f).semantics { heading() }, style = MaterialTheme.typography.titleLarge)
    }
}

// The search in the same surface as the conversation's field.
@Composable
internal fun SearchField(query: String, onQuery: (String) -> Unit) = TextField(
    value = query,
    onValueChange = onQuery,
    modifier = Modifier.fillMaxWidth().testTag(PAST_SEARCH_TAG),
    placeholder = { Text(stringResource(R.string.past_search), style = ConversationLook.text) },
    textStyle = ConversationLook.text,
    singleLine = true,
    shape = RoundedCornerShape(24.dp),
    colors = TextFieldDefaults.colors(
        focusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh, unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent,
    ),
)

@Composable
private fun Note(@StringRes text: Int) {
    Text(stringResource(text), Modifier.padding(vertical = 12.dp), style = ConversationLook.quiet, color = ConversationLook.muted)
}

/**
 * What one read of the list was for: the search field's text and the deletions that the list had seen. toString prints
 * no words.
 */
private data class ListRead(val query: String, val deletions: Int) {
    override fun toString(): String = "ListRead(query=${query.length} chars, deletions=$deletions)"
}

/** How long the owner's typing pauses before the search runs. */
private const val SEARCH_DELAY_MILLIS = 300L
