package dev.kestrel.conversation.transcript

import dev.kestrel.agent.transcript.TurnEvent
import dev.kestrel.providers.chat.Part
import java.util.concurrent.ConcurrentHashMap

/**
 * The screenshots of the runs that live (spec 22.2.1; plan 8B): each result that carried one keeps its bytes here, as they
 * went to the provider, with their black boxes and numbers, until its run's end, so that the conversation screen shows a
 * screenshot only while its run is in memory. Nothing of it is stored or logged. The engine's loop gives it the events;
 * the screen reads it from its own thread.
 */
class LiveScreenshots {
    private val images = ConcurrentHashMap<Pair<String, String>, Part.Image>()

    /** A run's [event]: a result with a screenshot keeps it, and the run's end lets go of every screenshot of the run. */
    fun seen(event: TurnEvent) {
        when (event) {
            is TurnEvent.ResultSent -> event.image?.let { images[event.run to event.call] = it }
            is TurnEvent.RunEnded -> images.keys.removeAll { it.first == event.run }
            else -> Unit
        }
    }

    /** The screenshot of call [call] of run [run], while the run lives. */
    fun image(run: String, call: String): Part.Image? = images[run to call]

    override fun toString(): String = "LiveScreenshots(images=${images.size})"
}
