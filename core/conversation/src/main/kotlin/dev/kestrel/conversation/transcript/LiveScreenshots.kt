package dev.kestrel.conversation.transcript

import dev.kestrel.agent.transcript.TurnEvent
import dev.kestrel.conversation.model.ConversationId
import dev.kestrel.providers.chat.Part
import java.util.concurrent.ConcurrentHashMap

/**
 * The screenshots of the open conversation's runs that live (spec 22.2.1; plan 8B): each result that carried one keeps
 * its bytes here, as they went to the provider, with their black boxes and numbers, until its run's end or its
 * conversation's close, whichever comes first, so that the conversation screen shows a screenshot only while its run is
 * in memory and no image outlives the open conversation. Nothing of it is stored or logged. The engine's loop gives it
 * the events and the closes; the screen reads it from its own thread.
 */
class LiveScreenshots {
    private class Shot(val conversation: ConversationId, val image: Part.Image)

    private val images = ConcurrentHashMap<Pair<String, String>, Shot>()

    /** A run's [event] in [conversation]: a result with a screenshot keeps it. */
    fun sent(conversation: ConversationId, event: TurnEvent.ResultSent) {
        event.image?.let { images[event.run to event.call] = Shot(conversation, it) }
    }

    /** Run [run] ended, whichever conversation is open now: every screenshot of the run goes. */
    fun ended(run: String) {
        images.keys.removeAll { it.first == run }
    }

    /** [conversation] closed, was left by a switch, or was deleted: every screenshot of its runs goes. */
    fun closed(conversation: ConversationId) {
        images.values.removeAll { it.conversation == conversation }
    }

    /** The screenshot of call [call] of run [run], while the run lives and its conversation is open. */
    fun image(run: String, call: String): Part.Image? = images[run to call]?.image

    override fun toString(): String = "LiveScreenshots(images=${images.size})"
}
