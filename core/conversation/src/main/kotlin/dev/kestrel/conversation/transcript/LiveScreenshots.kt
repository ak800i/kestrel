package dev.kestrel.conversation.transcript

import dev.kestrel.agent.transcript.TurnEvent
import dev.kestrel.conversation.model.ConversationId
import dev.kestrel.providers.chat.Part

/**
 * The screenshots of the open conversation's runs that live (spec 22.2.1; plan 8B): each result that carried one keeps
 * its bytes here, as they went to the provider, with their black boxes and numbers, until its run's end or its
 * conversation's close, whichever comes first, so that the conversation screen shows a screenshot only while its run is
 * in memory and no image outlives the open conversation. They hold at most [maxBytes] together, the oldest going first,
 * so that a long run of `look_closer` keeps only its newest; a row whose image went says "Screenshot sent". Nothing of it
 * is stored or logged. Any thread may call it.
 */
class LiveScreenshots(private val maxBytes: Long = MAX_BYTES) {
    private class Shot(val conversation: ConversationId, val image: Part.Image)

    private val lock = Any()

    // In the order in which they came, the oldest first.
    private val images = LinkedHashMap<Pair<String, String>, Shot>()
    private var bytes = 0L

    /** A run's [event] in [conversation]: a result with a screenshot keeps it, within the budget. */
    fun sent(conversation: ConversationId, event: TurnEvent.ResultSent) {
        val image = event.image ?: return
        synchronized(lock) {
            remove(event.run to event.call)
            if (image.bytes.size > maxBytes) return
            images[event.run to event.call] = Shot(conversation, image)
            bytes += image.bytes.size
            val oldest = images.keys.iterator()
            while (bytes > maxBytes) {
                val key = oldest.next()
                bytes -= images.getValue(key).image.bytes.size
                oldest.remove()
            }
        }
    }

    /** Run [run] ended, whichever conversation is open now: every screenshot of the run goes. */
    fun ended(run: String) = removeAll { key, _ -> key.first == run }

    /** [conversation] closed, was left by a switch, or was deleted: every screenshot of its runs goes. */
    fun closed(conversation: ConversationId) = removeAll { _, shot -> shot.conversation == conversation }

    /** The screenshot of call [call] of run [run], while the run lives, its conversation is open and the budget keeps it. */
    fun image(run: String, call: String): Part.Image? = synchronized(lock) { images[run to call]?.image }

    override fun toString(): String = "LiveScreenshots(images=${synchronized(lock) { images.size }})"

    private fun remove(key: Pair<String, String>) {
        images.remove(key)?.let { bytes -= it.image.bytes.size }
    }

    private fun removeAll(which: (Pair<String, String>, Shot) -> Boolean) = synchronized(lock) {
        val iterator = images.entries.iterator()
        while (iterator.hasNext()) {
            val (key, shot) = iterator.next()
            if (which(key, shot)) {
                bytes -= shot.image.bytes.size
                iterator.remove()
            }
        }
    }

    companion object {
        /** The screenshots' budget in memory: 16 MB. */
        const val MAX_BYTES = 16L * 1024 * 1024
    }
}
