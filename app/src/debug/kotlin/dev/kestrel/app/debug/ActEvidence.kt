package dev.kestrel.app.debug

import dev.kestrel.conversation.machine.ConversationEvent
import dev.kestrel.conversation.model.OwnerInput

/** Fixed categories for the clean diagnostic; no identifiers, input words or options are emitted. */
internal class ActEvidence {
    private val claimed = LinkedHashSet<Long>()
    private val sources = LinkedHashMap<Long, String>()

    fun claimed(number: Long) {
        claimed += number
        while (claimed.size > 256) claimed.remove(claimed.first())
    }

    fun listening(number: Long, transcript: Boolean, hook: Boolean, clip: Boolean, dispatch: String = "unobserved", recorded: Boolean = false) {
        val source = when {
            clip -> "clip"
            hook -> "hook-transcript"
            transcript -> "unclaimed-transcript"
            else -> "listening-control"
        }
        sources[number] = "dispatch=$dispatch audio=${if (recorded) "yes" else "no"} source=$source"
        while (sources.size > 256) sources.remove(sources.keys.first())
    }

    fun line(event: ConversationEvent, input: OwnerInput?, number: Long): String {
        val claim = if (number in claimed) "released" else "unseen"
        return "unclaimed event=${event.javaClass.simpleName} channel=${input?.channel ?: "tap"} " +
            "intent=${input?.intent?.javaClass?.simpleName ?: "tap"} claim=$claim options=${if (input?.options?.isNotEmpty() == true) "yes" else "no"}" +
            sources[number]?.let { " $it" }.orEmpty()
    }
}
