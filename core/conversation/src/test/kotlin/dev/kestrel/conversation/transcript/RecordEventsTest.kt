package dev.kestrel.conversation.transcript

import dev.kestrel.agent.EndReason
import dev.kestrel.conversation.context.RecordBuilder
import dev.kestrel.conversation.model.InputChannel
import dev.kestrel.conversation.model.LineKind
import org.junit.Assert.assertEquals
import org.junit.Test

/** The record's lines as the transcript's events (spec 22.2.2; plan 8A). */
class RecordEventsTest {
    private val started = RecordBuilder.started(1, 0, InputChannel.TEXT, "Read my latest SMS")

    @Test
    fun aNewRecordsRequestIsTheOwnersFirstLine() {
        assertEquals(listOf(TranscriptEvent.OwnerLine(OwnerLineKind.REQUEST, "Read my latest SMS", InputChannel.TEXT)), RecordEvents.started(started))
    }

    @Test
    fun eachLineThatAChangeAddsAndTheFinalAnswerAreEventsInTheirOrder() {
        var record = RecordBuilder.line(started, LineKind.KESTREL_SAID, "On it.", null)
        val said = RecordEvents.changed(started, record)
        val before = record
        record = RecordBuilder.line(record, LineKind.KESTREL_ASKED, "Which one?", null)
        record = RecordBuilder.line(record, LineKind.OWNER_ANSWERED, "The newest", InputChannel.VOICE)
        record = RecordBuilder.line(record, LineKind.OWNER_STEERED, "Only from Mila", InputChannel.TEXT)
        record = RecordBuilder.ended(record, EndReason.FINISHED, "Mila wrote: Ambar at 8.")

        assertEquals(listOf(TranscriptEvent.KestrelLine(KestrelLineKind.SAID, "On it.")), said)
        assertEquals(
            listOf(
                TranscriptEvent.KestrelLine(KestrelLineKind.ASKED, "Which one?"),
                TranscriptEvent.OwnerLine(OwnerLineKind.ANSWERED, "The newest", InputChannel.VOICE),
                TranscriptEvent.OwnerLine(OwnerLineKind.STEERED, "Only from Mila", InputChannel.TEXT),
                TranscriptEvent.KestrelLine(KestrelLineKind.ANSWER, "Mila wrote: Ambar at 8."),
            ),
            RecordEvents.changed(before, record),
        )
        assertEquals(emptyList<TranscriptEvent>(), RecordEvents.changed(record, RecordBuilder.allowed(record, emptySet())))
    }

    // A record keeps at most 200 lines; a line that pushed out the oldest one is still the change's event.
    @Test
    fun aLineThatPushedOutTheRecordsOldestStillCounts() {
        val full = (1..RecordBuilder.MAX_LINES).fold(started) { record, n -> RecordBuilder.line(record, LineKind.KESTREL_SAID, "Line $n", null) }

        val next = RecordBuilder.line(full, LineKind.NOTE, "A note", null)

        assertEquals(listOf(TranscriptEvent.KestrelLine(KestrelLineKind.NOTE, "A note")), RecordEvents.changed(full, next))
    }
}
