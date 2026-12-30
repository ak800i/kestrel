package dev.kestrel.datatools.notifications

import dev.kestrel.agent.port.DataLine
import dev.kestrel.agent.port.NotificationWatch
import kotlinx.coroutines.CompletableDeferred

/** One task's watch over what the listener sees (main spec 11.7), by the rule of [news]. The listener's calls come on Android's main thread. */
internal class ListenerWatch(private val news: NotificationNews, private val line: (NotificationFacts) -> DataLine, private val forget: (ListenerWatch) -> Unit) : NotificationWatch {
    private val lock = Any()
    private val first = CompletableDeferred<DataLine?>()

    override val there: Boolean = news.there

    // Android may also have disconnected the listener for a moment, and at the wait's end Kestrel then doesn't know either.
    override val lost: Boolean get() = !KestrelNotificationListener.connected.value

    override suspend fun arrives(): DataLine? = first.await()

    fun posted(facts: NotificationFacts) {
        synchronized(lock) { news.posted(facts) }?.let { first.complete(line(it)) }
    }

    fun removed(key: String) = synchronized(lock) { news.removed(key) }

    fun accessLost() {
        first.complete(null)
    }

    override fun close() = forget(this)

    override fun toString(): String = "ListenerWatch($news)"
}
