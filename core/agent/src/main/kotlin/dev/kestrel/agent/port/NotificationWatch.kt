package dev.kestrel.agent.port

/**
 * The notification that a task waits for (spec 11.4): one of the app [packageName], from the person [from], that holds
 * [words]; what is null may be anything. The names and words are the model's reading of the owner's.
 */
data class NotificationWanted(val packageName: String?, val from: String?, val words: String?) {
    override fun toString(): String = "NotificationWanted(app=${packageName != null}, from=${from != null}, words=${words != null})"
}

/**
 * Kestrel's look at the notifications that arrive from the moment that it began, until it is closed (spec 11.7). What showed
 * before it, also when its app posts it again, never counts.
 */
interface NotificationWatch : AutoCloseable {
    /** Whether a notification that fits showed already when the watch began. */
    val there: Boolean

    /** Whether Android doesn't show Kestrel the notifications now, as after its notification access was turned off. */
    val lost: Boolean

    /** Waits for the first new notification that fits and returns it, only with what is new in it; null once the watch is [lost]. */
    suspend fun arrives(): DataLine?

    override fun close()
}
