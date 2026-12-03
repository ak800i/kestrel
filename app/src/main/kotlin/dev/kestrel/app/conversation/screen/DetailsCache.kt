package dev.kestrel.app.conversation.screen

import dev.kestrel.agent.transcript.TurnEvent
import dev.kestrel.conversation.transcript.EventDetails
import dev.kestrel.conversation.transcript.TranscriptEvent
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * What the cache holds for the items (plan 8B): the [details] that it read by `seq`, and the events whose read [failed],
 * whose rows say so. toString prints only counts.
 */
internal data class HeldDetails(val details: Map<Long, EventDetails> = emptyMap(), val failed: Set<Long> = emptySet()) {
    override fun toString(): String = "HeldDetails(details=${details.size}, failed=${failed.size})"
}

/**
 * The details of a transcript's expanded rows (spec 22.2.4; plan 8B): [read] reads, decrypts and inflates an event's
 * details only when an expanded row on the screen reads them, on [background], never on the caller's thread, and the
 * cache keeps at most [MAX_EVENTS] events or [MAX_TEXT_BYTES] of their text, the least recently used going first, except
 * the details of the rows on the screen, which it keeps while they are there. A read that fails is reported to [report]
 * by its class, and its row says so instead of "Loading…"; it is read again once its row has left the screen and comes
 * back, as when the owner collapses it and expands it again. [held] is what the items read. Any thread may call [show].
 */
internal class DetailsCache(
    private val read: suspend (Long) -> EventDetails,
    private val scope: CoroutineScope,
    private val report: (String, Throwable) -> Unit,
    private val background: CoroutineDispatcher = Dispatchers.Default,
) {
    private class Entry(val details: EventDetails, val bytes: Long)

    private val lock = Any()

    // In the order of their use, the least recently used first.
    private val entries = LinkedHashMap<Long, Entry>(MAX_EVENTS, LOAD_FACTOR, true)
    private val loading = mutableSetOf<Long>()
    private val failed = mutableSetOf<Long>()
    private var shown = emptySet<Long>()
    private var bytes = 0L
    private val state = MutableStateFlow(HeldDetails())

    val held: StateFlow<HeldDetails> = state.asStateFlow()

    /**
     * The rows on the screen read [seqs]: those that the cache holds are used now and kept while they are on the screen,
     * and the others are read, except those whose read failed while their rows stayed on the screen.
     */
    fun show(seqs: Set<Long>) {
        val missing = synchronized(lock) {
            shown = seqs
            failed.retainAll(seqs)
            seqs.forEach { entries[it] }
            trim()
            seqs.filter { it !in entries && it !in failed && loading.add(it) }
        }
        for (seq in missing) scope.launch(background) { load(seq) }
    }

    private suspend fun load(seq: Long) {
        val details = try {
            read(seq)
        } catch (e: CancellationException) {
            synchronized(lock) { loading -= seq }
            throw e
        } catch (e: Exception) {
            report("Reading a transcript's details", e)
            synchronized(lock) {
                loading -= seq
                failed += seq
                publish()
            }
            return
        }
        synchronized(lock) {
            loading -= seq
            put(seq, details)
        }
    }

    private fun put(seq: Long, details: EventDetails) {
        val entry = Entry(details, weight(details))
        entries.remove(seq)?.let { bytes -= it.bytes }
        entries[seq] = entry
        bytes += entry.bytes
        trim()
    }

    // The bound takes the least recently used of the details that no row on the screen reads.
    private fun trim() {
        while (entries.size > MAX_EVENTS || bytes > MAX_TEXT_BYTES) {
            val eldest = entries.entries.firstOrNull { it.key !in shown } ?: break
            bytes -= eldest.value.bytes
            entries.remove(eldest.key)
        }
        publish()
    }

    private fun publish() {
        state.value = HeldDetails(entries.mapValues { it.value.details }, failed.toSet())
    }

    override fun toString(): String = "DetailsCache(events=${entries.size}, bytes=$bytes, failed=${failed.size})"

    companion object {
        const val MAX_EVENTS = 16
        const val MAX_TEXT_BYTES = 4 * 1024 * 1024
        private const val LOAD_FACTOR = 0.75f

        // The bytes of an event's texts in memory, two per character, which the bound counts.
        internal fun weight(details: EventDetails): Long {
            val event = (details as? EventDetails.Readable)?.event ?: return 0
            val chars = when (event) {
                is TranscriptEvent.OwnerLine -> event.text.length
                is TranscriptEvent.KestrelLine -> event.text.length
                is TranscriptEvent.Suggested -> 0
                is TranscriptEvent.Run -> when (val run = event.event) {
                    is TurnEvent.RunInput -> run.parts.sumOf { it.text.length }
                    is TurnEvent.ResponseReceived ->
                        (run.text?.length ?: 0) + (run.summary?.length ?: 0) + run.calls.sumOf { it.arguments.toString().length } + (run.unusable?.text?.length ?: 0)
                    is TurnEvent.ResultSent -> (run.line?.length ?: 0) + (run.body?.length ?: 0)
                    is TurnEvent.MessageSent -> run.text.length
                    is TurnEvent.GuidanceArrived -> run.text.length
                    is TurnEvent.CallDecided -> run.text?.length ?: 0
                    is TurnEvent.RunStarted -> run.routine?.length ?: 0
                    is TurnEvent.RequestSent, is TurnEvent.RequestFailed, is TurnEvent.RunEnded -> 0
                }
            }
            return 2L * chars
        }
    }
}
