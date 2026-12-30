package dev.kestrel.app.settings

import android.text.format.Formatter
import androidx.annotation.StringRes
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import dev.kestrel.agent.memory.SkillDraft
import dev.kestrel.app.R
import dev.kestrel.app.clockForm
import dev.kestrel.app.conversation.screen.Chunks
import dev.kestrel.app.conversation.screen.ConversationLook
import dev.kestrel.app.conversation.screen.DayTitle
import dev.kestrel.app.conversation.screen.Glyph
import dev.kestrel.app.conversation.screen.Glyphs
import dev.kestrel.app.conversation.screen.PastList
import dev.kestrel.app.conversation.screen.StepIcon
import dev.kestrel.app.conversation.screen.StoredText
import dev.kestrel.app.conversation.screen.stateColor
import dev.kestrel.app.conversation.screen.stateGlyph
import dev.kestrel.conversation.engine.HistoryDeletion
import dev.kestrel.conversation.model.ConversationId
import dev.kestrel.privacy.logs.ActivityEvent
import dev.kestrel.privacy.logs.ActivityKind
import dev.kestrel.privacy.logs.LogEntry
import dev.kestrel.privacy.logs.LogStore
import dev.kestrel.privacy.logs.NetworkEvent
import dev.kestrel.privacy.logs.NetworkOutcome
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.ZoneId

/**
 * The activity log by day and by task (spec 13.5), in the conversation's words: the days and the tasks newest first, as the
 * past conversations are, and a task's steps in the order in which they happened. A tap on a task shows its steps, and a tap
 * on a step the log's own entries. [onConversation] opens the conversation that a task belongs to.
 */
@Composable
internal fun ActivityLogPage(
    data: SettingsData,
    onExport: () -> Unit,
    onConversation: (ConversationId) -> Unit,
    onBack: () -> Unit,
    nowWall: () -> Long = System::currentTimeMillis,
) {
    val open = rememberOpenRows()
    val load: suspend (Int) -> LogRead<ActivityPart> = { limit ->
        val entries = data.activityLog(limit)
        LogRead(ActivityStory.of(entries, data.openTask), more = entries.size == limit)
    }
    LogPage(R.string.settings_activity_log, R.string.logs_activity_intro, load, data, onExport, onBack) { read ->
        days(read.parts, { it.atMillis }, nowWall, { ActivityWords.day(it) }) { part ->
            when (part) {
                is ActivityPart.Note -> logLine(part.line, open, inTask = false)
                is ActivityPart.Task -> {
                    val key = "task-${part.ids.first()}"
                    item(key) { TaskRow(part, read.more, open.has(key)) { open.toggle(key) } }
                    if (open.has(key)) {
                        for (line in part.lines) logLine(line, open, inTask = true)
                        item("$key-foot") { TaskFoot(part, data, onConversation) }
                    }
                }
            }
        }
    }
}

/**
 * The network log by day, by task and by whom Kestrel contacted (spec 13.5), in the order of the activity log's page. A tap on
 * a contact shows its requests: each at its start's time, "Running" while it runs, and with its sizes and its duration once it
 * ended (design D14 of sub-project 6). A request that runs, or that Kestrel's process cut off, shows no sizes, because they are
 * measured only at its end.
 */
@Composable
internal fun NetworkLogPage(data: SettingsData, onExport: () -> Unit, onBack: () -> Unit, nowWall: () -> Long = System::currentTimeMillis) {
    val open = rememberOpenRows()
    // A task's request never changes, so each is looked up once while the page shows.
    val requests = remember(data) { mutableMapOf<String, String>() }
    val load: suspend (Int) -> LogRead<NetworkPart> = { limit ->
        val entries = data.networkLog(limit)
        val parts = NetworkStory.of(entries)
        requests += data.taskRequests(parts.mapNotNull { part -> part.task?.takeUnless { it in requests }?.let { it to part.atMillis } }.toMap())
        LogRead(NetworkStory.joined(parts, requests), more = entries.size == limit)
    }
    LogPage(R.string.settings_network_log, R.string.logs_network_intro, load, data, onExport, onBack) { read ->
        days(read.parts, { it.atMillis }, nowWall, { own -> trafficText(own.flatMap { it.events }) }) { part ->
            part.task?.let { task -> item("task-$task") { NetworkTaskTitle(requests[task], task, part.atMillis) } }
            for (contact in part.contacts) {
                val key = "contact-${contact.key}"
                item(key) { ContactRow(contact, part.atMillis.takeIf { part.task == null }, open.has(key)) { open.toggle(key) } }
                if (open.has(key)) {
                    items(contact.requests, { "request-${it.id}" }) { NetworkRequest(it) }
                    val tasks = contact.events.mapNotNull { it.taskId }.distinct()
                    if (tasks.isNotEmpty()) item("$key-foot") { ExportedAs(tasks.joinToString(", "), Modifier.taskLine()) }
                }
            }
        }
    }
}

/** The keys of the rows whose details show. */
private class OpenRows(private val keys: Set<String>, private val change: (Set<String>) -> Unit) {
    fun has(key: String): Boolean = key in keys

    fun toggle(key: String) = change(if (key in keys) keys - key else keys + key)
}

@Composable
private fun rememberOpenRows(): OpenRows {
    var keys by rememberSaveable { mutableStateOf(emptySet<String>()) }
    return OpenRows(keys) { keys = it }
}

/** What a page read of its log: its [parts], oldest first, and whether the log may hold [more] than it read. */
private class LogRead<T>(val parts: List<T>, val more: Boolean)

/**
 * A log page: the Back button, what the page shows, buttons that export both logs and delete the history (spec 13.5; design
 * 9.7 of sub-project 7), why a deletion did not happen, and the log, which it reads again when the logs changed, so that a
 * running task and a running request are followed to their ends. It reads the newest entries, and earlier ones at a tap (design
 * D32 item 47 of sub-project 5); the export holds them all.
 */
@Composable
private fun <T> LogPage(
    @StringRes title: Int,
    @StringRes intro: Int,
    load: suspend (limit: Int) -> LogRead<T>,
    data: SettingsData,
    onExport: () -> Unit,
    onBack: () -> Unit,
    content: LazyListScope.(LogRead<T>) -> Unit,
) {
    var read by remember { mutableStateOf<LogRead<T>?>(null) }
    var limit by rememberSaveable { mutableIntStateOf(LogStore.DEFAULT_LIMIT) }
    var confirmingDelete by rememberSaveable { mutableStateOf(false) }
    var deletion by rememberSaveable { mutableStateOf<HistoryDeletion?>(null) }
    val scope = rememberCoroutineScope()
    // A read that has begun ends before the next one, so that the page also changes while a task writes faster than it reads.
    LaunchedEffect(data, limit) { data.logChanges.conflate().collect { read = load(limit) } }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp)) {
        item { PageHeader(stringResource(title), onBack) }
        item { Text(stringResource(intro), Modifier.padding(vertical = 8.dp), style = ConversationLook.quiet, color = ConversationLook.muted) }
        item {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = onExport) { Text(stringResource(R.string.logs_export)) }
                OutlinedButton(onClick = { confirmingDelete = true }) { Text(stringResource(R.string.logs_delete)) }
            }
        }
        when (deletion) {
            HistoryDeletion.REFUSED -> item { Text(stringResource(R.string.logs_delete_refused)) }
            HistoryDeletion.FAILED -> item { Text(stringResource(R.string.logs_delete_failed)) }
            HistoryDeletion.DELETED, null -> Unit
        }
        val shown = read
        when {
            shown == null -> item { Text(stringResource(R.string.logs_loading)) }
            shown.parts.isEmpty() -> item { Text(stringResource(R.string.logs_empty)) }
            else -> {
                content(shown)
                if (shown.more) item { TextButton(onClick = { limit += LogStore.DEFAULT_LIMIT }) { Text(stringResource(R.string.logs_earlier)) } }
            }
        }
    }
    if (confirmingDelete) {
        AlertDialog(
            onDismissRequest = { confirmingDelete = false },
            text = { Text(stringResource(R.string.logs_delete_question)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirmingDelete = false
                        scope.launch { deletion = data.deleteHistory() }
                    },
                ) { Text(stringResource(R.string.logs_delete_confirm)) }
            },
            dismissButton = {
                TextButton(onClick = { confirmingDelete = false }) { Text(stringResource(R.string.logs_delete_cancel)) }
            },
        )
    }
}

// The parts, oldest first, as days with the newest first, each with what it held in brief and a line between its parts.
private fun <T> LazyListScope.days(
    parts: List<T>,
    at: (T) -> Long,
    nowWall: () -> Long,
    brief: @Composable (List<T>) -> String?,
    part: LazyListScope.(T) -> Unit,
) {
    val zone = ZoneId.systemDefault()
    for ((day, own) in parts.asReversed().groupBy { PastList.day(at(it), zone) }) {
        item("day-$day") {
            Column(Modifier.padding(bottom = 8.dp)) {
                DayTitle(PastList.dayTitle(at(own.first()), zone, nowWall()))
                brief(own)?.let { Text(it, style = ConversationLook.small, color = ConversationLook.muted) }
            }
        }
        own.forEachIndexed { index, one ->
            if (index > 0) item { HorizontalDivider(Modifier.padding(vertical = 4.dp), color = MaterialTheme.colorScheme.outlineVariant) }
            part(one)
        }
    }
}

/** A task in brief: when it began, the owner's request, how it ended, and what came of it or why it ended. */
@Composable
private fun TaskRow(task: ActivityPart.Task, more: Boolean, expanded: Boolean, onToggle: () -> Unit) {
    Column(Modifier.fillMaxWidth().expands(expanded, onToggle).padding(vertical = 8.dp), Arrangement.spacedBy(4.dp)) {
        TimeText(task.atMillis)
        val unknown = if (more) R.string.log_task_earlier else R.string.log_task_unknown
        Text(task.request ?: stringResource(if (task.draft) R.string.log_task_draft else unknown), style = ConversationLook.text)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            val color = task.state?.let { stateColor(it) } ?: ConversationLook.muted
            task.state?.let { Glyph(stateGlyph(it), tint = color) }
            val words = buildAnnotatedString {
                task.state?.let {
                    withStyle(SpanStyle(color, fontWeight = FontWeight.Medium)) { append(it.words) }
                    append(" · ")
                }
                append(ActivityWords.brief(task))
            }
            Text(words, Modifier.weight(1f, fill = false), style = ConversationLook.quiet, color = ConversationLook.muted)
            Chevron(expanded)
        }
        task.said?.let { Text(it, style = ConversationLook.quiet) }
    }
}

// Under a task's steps: the way to its conversation while it is kept, and the task's name in an exported file.
@Composable
private fun TaskFoot(task: ActivityPart.Task, data: SettingsData, onConversation: (ConversationId) -> Unit) {
    val conversation by produceState<ConversationId?>(null, task.ids.first()) { if (task.request != null) value = data.conversationAt(task.atMillis) }
    Column(Modifier.padding(start = 16.dp, bottom = 8.dp)) {
        conversation?.let { id -> TextButton(onClick = { onConversation(id) }) { Text(stringResource(R.string.log_task_conversation)) } }
        ExportedAs(task.ids.joinToString(", "), Modifier.padding(horizontal = 12.dp))
    }
}

// The name by which the task's entries can be found in an exported file.
@Composable
private fun ExportedAs(name: String, modifier: Modifier) =
    Text(stringResource(R.string.log_task_exported, name), modifier.padding(vertical = 4.dp), style = ConversationLook.small, color = ConversationLook.muted)

// One line, and under it the log's own entries while it is open.
private fun LazyListScope.logLine(line: LogLine, open: OpenRows, inTask: Boolean) {
    val key = "line-${line.key}"
    item(key) { LineRow(line, inTask, open.has(key)) { open.toggle(key) } }
    if (!open.has(key)) return
    for (entry in line.raw) {
        item("$key-${entry.id}") { RawHeading(entry, Modifier.details(inTask)) }
        itemsIndexed(Chunks.of(entry.event.text), { index, _ -> "$key-${entry.id}-$index" }) { _, text -> StoredText(text, Modifier.details(inTask)) }
    }
}

@Composable
private fun LineRow(line: LogLine, inTask: Boolean, expanded: Boolean, onToggle: () -> Unit) {
    val opens = if (line.raw.isEmpty()) Modifier else Modifier.expands(expanded, onToggle)
    val within = if (inTask) opens.taskLine() else opens
    Row(within.fillMaxWidth().heightIn(min = 48.dp).padding(vertical = 4.dp), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
        val color = if (line.problem) MaterialTheme.colorScheme.error else ConversationLook.muted
        Glyph(if (line.problem) Glyphs.DOUBT else Glyphs.of(line.icon), tint = color)
        Column(Modifier.weight(1f)) {
            if (!inTask) TimeText(line.atMillis)
            Text(line.words, style = ConversationLook.quiet, color = ConversationLook.muted)
            line.note?.let { Text(it, style = ConversationLook.quiet, color = if (line.problem) color else MaterialTheme.colorScheme.onSurface) }
        }
        if (line.raw.isNotEmpty()) Chevron(expanded)
    }
}

@Composable
private fun RawHeading(entry: LogEntry<ActivityEvent>, modifier: Modifier) = Text(
    stringResource(R.string.log_raw_heading, stringResource(rawLabel(entry.event.kind)), secondsText(entry.timestampMillis)),
    modifier.padding(top = 8.dp, bottom = 2.dp),
    style = ConversationLook.small,
    fontWeight = FontWeight.Medium,
)

/** The request of a task, over whom Kestrel contacted for it. */
@Composable
private fun NetworkTaskTitle(request: String?, task: String, atMillis: Long) {
    Column(Modifier.padding(top = 8.dp), Arrangement.spacedBy(4.dp)) {
        TimeText(atMillis)
        val unknown = if (SkillDraft.isDraft(task)) R.string.log_task_draft else R.string.log_task_unknown
        Text(request ?: stringResource(unknown), style = ConversationLook.text)
    }
}

/** Whom Kestrel contacted, how often, at which addresses and how much it sent, with what did not go as usual. */
@Composable
private fun ContactRow(contact: NetworkContact, atMillis: Long?, expanded: Boolean, onToggle: () -> Unit) {
    val events = contact.events
    Row(
        Modifier.fillMaxWidth().expands(expanded, onToggle).heightIn(min = 48.dp).padding(vertical = 6.dp),
        Arrangement.spacedBy(8.dp),
        Alignment.CenterVertically,
    ) {
        Glyph(Glyphs.of(contactIcon(contact.purpose)), tint = ConversationLook.muted)
        Column(Modifier.weight(1f)) {
            atMillis?.let { TimeText(it) }
            Text(stringResource(R.string.log_contact, contact.purpose.words, NetworkWords.requests(events.size)), style = ConversationLook.quiet)
            Text(listOfNotNull(NetworkWords.hosts(events), amountText(events)).joinToString(" · "), style = ConversationLook.small, color = ConversationLook.muted)
            NetworkWords.problems(events)?.let { Text(it, style = ConversationLook.small, color = MaterialTheme.colorScheme.error) }
        }
        Chevron(expanded)
    }
}

/** One request with everything that the log holds of it, and in plain words why it got no useful answer. */
@Composable
private fun NetworkRequest(entry: LogEntry<NetworkEvent>) {
    val event = entry.event
    Column(Modifier.taskLine().fillMaxWidth().padding(vertical = 6.dp)) {
        val outcome = stringResource(if (NetworkWords.refused(event)) R.string.log_outcome_refused else outcomeLabel(event.outcome))
        Text(stringResource(R.string.log_raw_heading, outcome, secondsText(entry.timestampMillis)), style = ConversationLook.quiet)
        NetworkWords.reason(event)?.let { Text(it, style = ConversationLook.small, color = MaterialTheme.colorScheme.error) }
        val facts = listOfNotNull(
            "${event.method} ${event.host}${event.path}",
            sizesText(event),
            event.status?.let { stringResource(R.string.log_network_status, it) },
            event.detail,
        )
        for (fact in facts) Text(fact, style = ConversationLook.small, color = ConversationLook.muted)
    }
}

/** The bytes that a request sent and received, with its duration when the entry has one; null while they are unknown. */
@Composable
private fun sizesText(event: NetworkEvent): String? {
    val requestBytes = event.requestBytes ?: return null
    val responseBytes = event.responseBytes ?: return null
    val sent = bytesText(requestBytes)
    val received = bytesText(responseBytes)
    val duration = event.durationMillis?.let(::durationText) ?: return stringResource(R.string.log_network_sizes, sent, received)
    return stringResource(R.string.log_network_sizes_in, sent, received, stringResource(duration.text, duration.amount))
}

@Composable
private fun bytesText(bytes: Long): String = Formatter.formatShortFileSize(LocalContext.current, bytes)

/**
 * "sent 1.2 MB, received 40 kB", or "sent no content, …"; null while nothing was measured. The sizes count a request's body, so one that only asks for a
 * page still gives the site the page's address.
 */
@Composable
private fun amountText(events: List<NetworkEvent>): String? {
    val traffic = Traffic.of(events) ?: return null
    val received = bytesText(traffic.received)
    return if (traffic.sent == 0L) stringResource(R.string.log_network_asked, received) else stringResource(R.string.log_network_traffic, bytesText(traffic.sent), received)
}

@Composable
private fun trafficText(events: List<NetworkEvent>): String =
    listOfNotNull(NetworkWords.requests(events.size), amountText(events), NetworkWords.problems(events)).joinToString(" · ")

@Composable
private fun TimeText(atMillis: Long) =
    Text(LocalContext.current.clockForm.time(Instant.ofEpochMilli(atMillis).atZone(ZoneId.systemDefault())), style = ConversationLook.small, color = ConversationLook.muted)

@Composable
private fun secondsText(atMillis: Long): String =
    LocalContext.current.clockForm.timeWithSeconds(Instant.ofEpochMilli(atMillis).atZone(ZoneId.systemDefault()))

@Composable
private fun Chevron(expanded: Boolean) = Glyph(if (expanded) Glyphs.UP else Glyphs.DOWN, tint = ConversationLook.muted)

// A tap shows or hides the row's details, and TalkBack says whether they show.
@Composable
private fun Modifier.expands(expanded: Boolean, onToggle: () -> Unit): Modifier {
    val state = stringResource(if (expanded) R.string.logs_expanded else R.string.logs_collapsed)
    return clickable(role = Role.Button, onClick = onToggle).semantics { stateDescription = state }
}

// The thin line along what belongs to the row above it, as the conversation draws it along a task's steps.
@Composable
private fun Modifier.taskLine(): Modifier {
    val line = MaterialTheme.colorScheme.outlineVariant
    return drawBehind { drawLine(line, Offset(LINE_AT.toPx(), 0f), Offset(LINE_AT.toPx(), size.height), 1.5.dp.toPx()) }.padding(start = 24.dp)
}

@Composable
private fun Modifier.details(inTask: Boolean): Modifier = (if (inTask) taskLine() else this).padding(start = 28.dp)

private val LINE_AT = 9.dp

private fun contactIcon(purpose: ContactPurpose): StepIcon = when (purpose) {
    ContactPurpose.PROVIDER, ContactPurpose.MODELS -> StepIcon.TALK
    ContactPurpose.SEARCH, ContactPurpose.PAGE -> StepIcon.WEB
    ContactPurpose.UPDATE_CHECK, ContactPurpose.UPDATE_DOWNLOAD, ContactPurpose.SPEECH_MODELS -> StepIcon.PHONE
    ContactPurpose.NOT_ALLOWED -> StepIcon.NOTE
}

@StringRes
private fun rawLabel(kind: ActivityKind): Int = when (kind) {
    ActivityKind.ACTION -> R.string.log_raw_action
    ActivityKind.NOTE -> R.string.log_raw_note
    ActivityKind.ERROR -> R.string.log_raw_error
    ActivityKind.PROMPT -> R.string.log_raw_prompt
    ActivityKind.REPLY -> R.string.log_raw_reply
    ActivityKind.SAFETY -> R.string.log_raw_safety
}

@StringRes
private fun outcomeLabel(outcome: NetworkOutcome): Int = when (outcome) {
    NetworkOutcome.COMPLETED -> R.string.log_outcome_completed
    NetworkOutcome.FAILED -> R.string.log_outcome_failed
    NetworkOutcome.BLOCKED -> R.string.log_outcome_blocked
    NetworkOutcome.RUNNING -> R.string.log_outcome_running
    NetworkOutcome.UNFINISHED -> R.string.log_outcome_unfinished
}

/** A text of the page with its number, such as a request's duration. */
internal data class CountedText(@StringRes val text: Int, val amount: Long)

/** A request's duration: in milliseconds below 10 s, else in whole seconds. */
internal fun durationText(millis: Long): CountedText =
    if (millis < 10_000) CountedText(R.string.log_network_millis, millis) else CountedText(R.string.log_network_seconds, millis / 1_000)
