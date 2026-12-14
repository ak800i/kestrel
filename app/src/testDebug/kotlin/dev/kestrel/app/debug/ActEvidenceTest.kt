package dev.kestrel.app.debug

import dev.kestrel.conversation.machine.ConversationEvent
import dev.kestrel.conversation.model.InputChannel
import dev.kestrel.conversation.model.InputIntent
import dev.kestrel.conversation.model.OwnerInput
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ActEvidenceTest {
    @Test
    fun separatesAnUnseenActFromAnExpiredHookClaimWithoutLoggingItsInput() {
        val evidence = ActEvidence()
        val input = OwnerInput(9999, InputChannel.VOICE, InputIntent.Command("private fixture"), 1000)
        val event = ConversationEvent.Input(input)
        assertEquals("unclaimed event=Input channel=VOICE intent=Command claim=unseen options=no", evidence.line(event, input, input.id))
        evidence.claimed(input.id)
        assertEquals("unclaimed event=Input channel=VOICE intent=Command claim=released options=no", evidence.line(event, input, input.id))
    }

    @Test
    fun identifiesTheListeningRouteWithoutKeepingATranscript() {
        val evidence = ActEvidence()
        val input = OwnerInput(9999, InputChannel.VOICE, InputIntent.Command("private fixture"), 1000)
        val event = ConversationEvent.Input(input)
        evidence.listening(input.id, transcript = true, hook = false, clip = false)
        assertTrue(evidence.line(event, input, input.id).endsWith("source=unclaimed-transcript"))
        evidence.listening(input.id, transcript = true, hook = true, clip = false)
        assertTrue(evidence.line(event, input, input.id).endsWith("source=hook-transcript"))
        evidence.listening(input.id, transcript = false, hook = false, clip = true)
        assertTrue(evidence.line(event, input, input.id).endsWith("source=clip"))
        evidence.listening(input.id, transcript = false, hook = false, clip = false)
        assertTrue(evidence.line(event, input, input.id).endsWith("source=listening-control"))
        evidence.listening(input.id, transcript = true, hook = false, clip = false, dispatch = "Heard", recorded = true)
        assertTrue(evidence.line(event, input, input.id).contains("dispatch=Heard audio=yes"))
        evidence.listening(input.id, transcript = true, hook = false, clip = false, dispatch = "CommandEnded", recorded = false)
        assertTrue(evidence.line(event, input, input.id).contains("dispatch=CommandEnded audio=no"))
    }
}
