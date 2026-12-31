package dev.kestrel.app.conversation.screen

import dev.kestrel.conversation.model.ConversationId
import dev.kestrel.conversation.transcript.EventKind
import dev.kestrel.conversation.transcript.EventSummary
import dev.kestrel.conversation.transcript.TranscriptStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * The summaries that a transcript's list holds (spec 22.2.4; plan 8B): its [events] in their order, whether they begin
 * with the conversation's first ([atStart]) and end with its newest ([atEnd]), what stands between the steps of the whole
 * conversation ([outline], [TranscriptStore.outline]) with every start and end of its [runs], the command of its first event ([firstEventCommand]), whether the first read has ended ([loaded]), and whether the first
 * read [failed], which the screen says instead of "Loading…". toString prints only counts.
 */
internal data class TranscriptWindow(
    val events: List<EventSummary> = emptyList(),
    val atStart: Boolean = false,
    val atEnd: Boolean = false,
    val outline: List<EventSummary> = emptyList(),
    val firstEventCommand: Int? = null,
    val loaded: Boolean = false,
    val failed: Boolean = false,
) {
    val runs: List<EventSummary> = outline.filter { it.kind == EventKind.RUN_STARTED || it.kind == EventKind.RUN_ENDED }

    /** Whether the page before it would let the conversation's newest events go. */
    val full: Boolean get() = atEnd && events.size + TranscriptPager.PAGE > TranscriptPager.MAX_EVENTS

    override fun toString(): String =
        "TranscriptWindow(events=${events.size}, atStart=$atStart, atEnd=$atEnd, runs=${runs.size}, loaded=$loaded, failed=$failed)"
}

/** What the pager reads of one conversation's transcript; [transcriptReads] reads the store, and the JVM tests a fake. */
internal interface TranscriptReads {
    suspend fun after(afterSeq: Long, limit: Int): List<EventSummary>

    suspend fun before(beforeSeq: Long, limit: Int): List<EventSummary>

    suspend fun outline(): List<EventSummary>

    /** The conversation's newest events, from memory, as the store stores them. */
    val appended: Flow<List<EventSummary>>
}

/** [conversation]'s transcript in [store]. */
internal fun transcriptReads(store: TranscriptStore, conversation: ConversationId): TranscriptReads = object : TranscriptReads {
    override suspend fun after(afterSeq: Long, limit: Int) = store.page(conversation, afterSeq, limit)

    override suspend fun before(beforeSeq: Long, limit: Int) = store.before(conversation, beforeSeq, limit)

    override suspend fun outline() = store.outline(conversation)

    override val appended: Flow<List<EventSummary>> = store.appended.filter { it.conversation == conversation }.map { it.events }

    override fun toString(): String = "TranscriptReads"
}

/**
 * A window of at most [MAX_EVENTS] summaries over one conversation's transcript (spec 22.2.4; plan 8B): it opens at the
 * newest page, loads the page before or after it as the list nears an edge ([nearStart], [nearEnd]) and drops the page
 * at the other edge, and joins the newest events that [reads] gives from memory while it holds the conversation's end; a
 * gap between what it holds and what came is read from the store, newest first and never more than the window holds.
 * While the owner reads older pages, the newest events wait in the store, and only the outline follows them. Its work starts
 * when it is made, in [scope]: it follows the newest events and then opens the window. Every read runs on [background];
 * one lock orders every change. A read that fails is reported to [report] by its class and keeps the window as it was:
 * a failed first read says so ([TranscriptWindow.failed]) and is tried again when the next events come, an edge's page is
 * asked for again as the list nears that edge again, and a gap is read again with the next events.
 */
internal class TranscriptPager(
    private val reads: TranscriptReads,
    private val scope: CoroutineScope,
    private val report: (String, Throwable) -> Unit,
    private val background: CoroutineDispatcher = Dispatchers.Default,
) {
    private val state = MutableStateFlow(TranscriptWindow())
    private val lock = Mutex()

    val window: StateFlow<TranscriptWindow> = state.asStateFlow()

    init {
        scope.launch(background) {
            launch(start = CoroutineStart.UNDISPATCHED) { reads.appended.collect { arrived(it) } }
            lock.withLock { open() }
        }
    }

    /** The list nears its first item: the page before the window comes, and the newest beyond [MAX_EVENTS] goes. */
    fun nearStart() {
        scope.launch(background) { lock.withLock { reading { older() } } }
    }

    /** The list nears its last item: the page after the window comes, and the oldest beyond [MAX_EVENTS] goes. */
    fun nearEnd() {
        scope.launch(background) { lock.withLock { reading { newer() } } }
    }

    /** Open a stretch after [mark] without walking back through every step. Keep a page above its line for context. */
    suspend fun reveal(mark: Long): Boolean = withContext(background) {
        lock.withLock {
            val now = state.value
            if (now.atStart || now.events.first().seq <= mark) return@withLock true
            reading {
                val preceding = reads.before(mark + 1, PAGE)
                val work = reads.after(mark, PAGE)
                state.value = now.copy(
                    events = preceding + work,
                    atStart = preceding.firstOrNull()?.seq?.let { it <= 1 } ?: true,
                    atEnd = work.size < PAGE,
                )
            }
        }
    }

    // A read that fails changes nothing of the window and is reported by its class; whether it failed is returned.
    private suspend fun reading(change: suspend () -> Unit): Boolean = try {
        change()
        true
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        report("Reading a transcript", e)
        false
    }

    private suspend fun open() {
        if (!reading { opened() }) state.value = state.value.copy(failed = true)
    }

    private suspend fun opened() {
        val newest = reads.before(Long.MAX_VALUE, PAGE)
        val first = newest.firstOrNull()
        val atStart = first == null || first.seq <= 1
        val command = when {
            first == null -> null
            atStart -> first.command
            else -> reads.after(0, 1).firstOrNull()?.command
        }
        state.value = TranscriptWindow(newest, atStart, atEnd = true, outline = reads.outline(), firstEventCommand = command, loaded = true)
    }

    private suspend fun older() {
        val now = state.value
        val first = now.events.firstOrNull() ?: return
        if (!now.loaded || now.atStart) return
        val page = reads.before(first.seq, PAGE)
        val all = page + now.events
        val kept = all.take(MAX_EVENTS)
        state.value = now.copy(events = kept, atStart = page.firstOrNull()?.let { it.seq <= 1 } ?: true, atEnd = now.atEnd && kept.size == all.size)
    }

    private suspend fun newer() {
        val now = state.value
        if (!now.loaded || now.atEnd) return
        val page = reads.after(now.events.lastOrNull()?.seq ?: 0, PAGE)
        val all = now.events + page
        val kept = all.takeLast(MAX_EVENTS)
        state.value = now.copy(events = kept, atEnd = page.size < PAGE, atStart = now.atStart && kept.size == all.size, outline = outlined(now.outline, page))
    }

    private suspend fun arrived(events: List<EventSummary>) = lock.withLock {
        val now = state.value
        // Before the window opens, the store holds what came, and the first read reads it; after a failed first read, the
        // events that came try it again.
        if (!now.loaded) {
            if (now.failed) open()
            return@withLock
        }
        if (!now.atEnd) {
            state.value = now.copy(outline = outlined(now.outline, events))
            return@withLock
        }
        reading { joined(now, events) }
    }

    // The events that came join the window's end; a gap between them is read from the store. A gap longer than the window
    // leaves the window with the newest events alone, and its outline is read again.
    private suspend fun joined(now: TranscriptWindow, events: List<EventSummary>) {
        val last = now.events.lastOrNull()?.seq ?: 0
        val fresh = events.filter { it.seq > last }
        val joined = if (fresh.isEmpty() || fresh.first().seq == last + 1) fresh else missing(last)
        val follows = joined.isEmpty() || joined.first().seq == last + 1
        val all = if (follows) now.events + joined else joined
        val kept = all.takeLast(MAX_EVENTS)
        state.value = now.copy(
            events = kept,
            atStart = follows && now.atStart && kept.size == all.size,
            outline = if (follows) outlined(now.outline, events + joined) else reads.outline(),
            firstEventCommand = now.firstEventCommand ?: if (follows) all.firstOrNull()?.command else reads.after(0, 1).firstOrNull()?.command,
        )
    }

    // The events after [last], from the store, a page at a time from the newest back, at most a window's: what a window
    // after the gap can hold.
    private suspend fun missing(last: Long): List<EventSummary> {
        val read = ArrayDeque<EventSummary>()
        var before = Long.MAX_VALUE
        while (read.size < MAX_EVENTS) {
            val page = reads.before(before, PAGE)
            val after = page.filter { it.seq > last }
            read.addAll(0, after)
            if (after.size < page.size || page.size < PAGE) break
            before = page.first().seq
        }
        return read.toList()
    }

    private fun outlined(outline: List<EventSummary>, events: List<EventSummary>): List<EventSummary> =
        (outline + events.filter { it.kind in TranscriptStore.OUTLINE }).distinctBy { it.seq }.sortedBy { it.seq }

    override fun toString(): String = "TranscriptPager(${state.value})"

    companion object {
        /** The summaries of one page (spec 22.2.4). */
        const val PAGE = TranscriptStore.PAGE

        /** The summaries that the window holds at most: 5 pages. */
        const val MAX_EVENTS = 5 * PAGE
    }
}
