package dev.kestrel.conversation.transcript

import dev.kestrel.agent.transcript.CallCost
import dev.kestrel.agent.transcript.CallStatus
import dev.kestrel.agent.transcript.TokenUsage
import dev.kestrel.agent.transcript.TurnEvent
import org.junit.Assert.assertEquals
import org.junit.Test

class InterruptedRunTest {
    // D55: a search costs credits beside the run's responses, and a run that the end of the process cut still counts them.
    @Test
    fun theTotalsHoldWhatACallCost() {
        val searched = TurnEvent.ResultSent(
            "run", "call-1", 1, 1, "web_search", CallStatus.DONE, "Result", null, screenshot = false, actionMillis = 120,
            spent = CallCost(0.25, TokenUsage(900, 80, 0, 0, 0, estimated = false)),
        )
        val plain = TurnEvent.ResultSent("run", "call-2", 2, 2, "back", CallStatus.DONE, "Result", null, screenshot = false, actionMillis = 120)
        val events = listOf(searched, plain).mapIndexed { index, event ->
            val summary = TranscriptCodec.summary(TranscriptCodec.encode(TranscriptEvent.Run(event)).summary)
            EventSummary("$index", index.toLong(), 1, "run", EventKind.RESULT_SENT, 0, summary, removed = false)
        }

        val end = InterruptedRun.end("run", events)

        assertEquals(0.25, end.credits, 1e-9)
        assertEquals(900L to 80L, end.usage.input to end.usage.output)
    }
}
