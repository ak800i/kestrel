package dev.kestrel.app.debug

import dev.kestrel.conversation.machine.ConversationEvent
import dev.kestrel.conversation.model.OwnerInput

/** Fixed categories for the clean diagnostic; no identifiers, input words or options are emitted. */
internal class ActEvidence {
    private val claimed = LinkedHashSet<Long>()

    fun claimed(number: Long) {
        claimed += number
        while (claimed.size > 256) claimed.remove(claimed.first())
    }

    fun line(event: ConversationEvent, input: OwnerInput?, number: Long): String {
        val claim = if (number in claimed) "released" else "unseen"
        return "unclaimed event=${event.javaClass.simpleName} channel=${input?.channel ?: "tap"} " +
            "intent=${input?.intent?.javaClass?.simpleName ?: "tap"} claim=$claim options=${if (input?.options?.isNotEmpty() == true) "yes" else "no"}"
    }
}
