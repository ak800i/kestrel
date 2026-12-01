package dev.kestrel.conversation.transcript

import dev.kestrel.agent.transcript.TurnEvent
import dev.kestrel.conversation.model.ConversationId
import dev.kestrel.providers.chat.Part
import kotlinx.coroutines.CancellationException

/**
 * The runs of Kestrel's process as the transcript follows them (spec 22.2.1 and 22.2.4; plan 8B), the one home of the
 * rule "every run gets its end, and images live only with their run": it knows the runs that this process started and
 * that have not ended ([running]), which no closing of cut runs may end; it keeps the screenshots that the open
 * conversation's runs send ([LiveScreenshots]) until each run's end or the conversation's close; and it gives the runs
 * that the end of an earlier process cut their interrupted end ([closeCut]). The engine's loop gives it the runs' events
 * ([event]) and the closes ([closed]); the screen reads [image] from its own thread.
 */
class RunLifecycle(
    private val transcript: TranscriptStore,
    private val wallMillis: () -> Long,
    private val report: (String, Throwable) -> Unit,
    private val screenshots: LiveScreenshots = LiveScreenshots(),
) {
    private val lock = Any()
    private val live = mutableSetOf<String>()

    /**
     * An [event] of [conversation]'s records; [open] says whether [conversation] is the open one, whose runs alone keep
     * their screenshots. A run's start makes it live, and its end ends it and lets go of its screenshots.
     */
    fun event(conversation: ConversationId, open: Boolean, event: TranscriptEvent) {
        when (val run = (event as? TranscriptEvent.Run)?.event) {
            is TurnEvent.RunStarted -> synchronized(lock) { live += run.run }
            is TurnEvent.RunEnded -> {
                synchronized(lock) { live -= run.run }
                screenshots.ended(run.run)
            }
            is TurnEvent.ResultSent -> if (open) screenshots.sent(conversation, run)
            else -> Unit
        }
    }

    /** [conversation] closed, was left by a switch, or was deleted: every screenshot of its runs goes. */
    fun closed(conversation: ConversationId) = screenshots.closed(conversation)

    /** The runs that this process started and that have not ended yet. */
    fun running(): Set<String> = synchronized(lock) { live.toSet() }

    /** The screenshot that call [call] of run [run] sent, while that run lives (spec 22.2.1). */
    fun image(run: String, call: String): Part.Image? = screenshots.image(run, call)

    /**
     * The runs of [conversation] that the end of an earlier process cut get their interrupted end, before the conversation
     * is restored or continued; the runs in [running], which this process runs, keep going. A failure is reported by its
     * class and leaves them as they are.
     */
    suspend fun closeCut(conversation: ConversationId, running: Set<String>) {
        try {
            transcript.closeUnfinished(conversation, running, wallMillis())
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            report("Ending the runs that a restart cut", e)
        }
    }

    override fun toString(): String = "RunLifecycle(running=${synchronized(lock) { live.size }}, $screenshots)"
}
