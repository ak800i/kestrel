package dev.kestrel.app.voice

import dev.kestrel.app.orchestrator.OfferNote
import kotlinx.coroutines.runBlocking

/**
 * What the "Ask Kestrel?" offer's device tests share (design spec, sections 22.7.2 and 22.7.4): the bar's words for an
 * unnamed "yes", how late after its deadline a test may see an offer end, and the logs' entries since a test started.
 * Nothing here reads or prints the owner's words: the activity log's offer entries are the fixed texts of [OfferNote].
 */
internal object OfferTests {
    /** How the feedback bar starts while a standing offer waits for the name after an unnamed "yes". */
    const val NEEDS_NAME_BAR = "Say 'Kestrel, yes' or tap Ask."

    /** How much later than its deadline a test may see an offer end: the polls of waitUntil and the step to the state. */
    const val DEADLINE_SLACK_MILLIS = 1_500L

    /** The activity log's entries of [note] from [since] on, in milliseconds of the wall clock. */
    fun notes(note: OfferNote, since: Long): Int =
        runBlocking { VoiceTests.graph.logs.activity() }.count { it.timestampMillis >= since && it.event.text == note.text }

    /** The network log's entries from [since] on, in milliseconds of the wall clock: no request may leave while an offer stands. */
    fun networkEntries(since: Long): Int = runBlocking { VoiceTests.graph.logs.network() }.count { it.timestampMillis >= since }
}
