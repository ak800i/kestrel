package dev.kestrel.agent.port

import kotlinx.coroutines.Deferred

/**
 * The notification that a task waits for (spec 11.4): one of the app [packageName], from the person [from], that holds
 * [words]; what is null may be anything. The names and words are the model's reading of the owner's.
 */
data class NotificationWanted(val packageName: String?, val from: String?, val words: String?) {
    override fun toString(): String = "NotificationWanted(app=${packageName != null}, from=${from != null}, words=${words != null})"
}

/**
 * Kestrel's look at the notifications that arrive from the moment that it began, until it is closed (spec 11.7). What showed
 * before it, also when its app posts it again, never counts. Every time here is one of [AgentClock.elapsedMillis].
 */
interface NotificationWatch : AutoCloseable {
    /** Whether a notification that fits showed already when the watch began. */
    val there: Boolean

    /** Whether Android had stopped showing Kestrel the notifications by [until] and still does not, as after its notification access was turned off. */
    fun lost(until: Long): Boolean

    /** The app of a new notification that came by [until] and names the wanted person, but not as the one who wrote it; null when none did. */
    fun unsure(until: Long): String?

    /** The first new notification that fits, or null once the owner turned notification access off. */
    val first: Deferred<Arrival?>

    /** Read at the end, even if the timer ran before the coroutine waiting for [first] resumed. Never waits for a later post. */
    suspend fun received(until: Long): Arrival? = if (first.isCompleted) first.await()?.takeIf { it.at <= until } else null

    override fun close()
}

/** A notification that a watch waited for: its [line], with only what is new in it, and when it came, [at], in [AgentClock.elapsedMillis]. */
class Arrival(val line: DataLine, val at: Long) {
    override fun toString(): String = "Arrival(at=$at)"
}
