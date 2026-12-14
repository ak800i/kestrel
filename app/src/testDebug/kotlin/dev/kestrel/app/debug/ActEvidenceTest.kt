package dev.kestrel.app.debug

import dev.kestrel.conversation.machine.ConversationEvent
import dev.kestrel.conversation.model.InputChannel
import dev.kestrel.conversation.model.InputIntent
import dev.kestrel.conversation.model.OwnerInput
import org.junit.Assert.assertEquals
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
}
