package dev.kestrel.datatools.notifications

import dev.kestrel.agent.port.Arrival
import dev.kestrel.agent.port.DataLine
import dev.kestrel.agent.port.NotificationWatch
import kotlinx.coroutines.CompletableDeferred

/**
 * One task's watch over what the listener sees (main spec 11.7), by the rule of [news]; [now] is the clock since the boot.
 * The listener's calls come on Android's main thread.
 */
internal class ListenerWatch(
    private val news: NotificationNews,
    private val line: (NotificationFacts) -> DataLine,
    private val now: () -> Long,
    private val forget: (ListenerWatch) -> Unit,
) : NotificationWatch {
    private val lock = Any()
    override val first = CompletableDeferred<Arrival?>()
    private var unsure: Pair<String, Long>? = null
    private var lostAt: Long? = null

    override val there: Boolean = news.there

    // Android may also have disconnected the listener for a moment, and at the wait's end Kestrel then doesn't know either.
    override fun lost(until: Long): Boolean = (synchronized(lock) { lostAt } ?: KestrelNotificationListener.disconnectedAt)?.let { it <= until } == true

    override fun unsure(until: Long): String? = synchronized(lock) { unsure }?.takeIf { it.second <= until }?.first

    fun posted(facts: NotificationFacts) {
        synchronized(lock) {
            if (first.isCompleted) return
            val at = now()
            when (val found = news.posted(facts)) {
                is NotificationNews.Found.Fits -> first.complete(Arrival(line(found.news), at))
                NotificationNews.Found.Unsure -> if (unsure == null) unsure = (facts.appLabel ?: facts.packageName) to at
                null -> Unit
            }
        }
    }

    fun removed(key: String) = synchronized(lock) { news.removed(key) }

    fun accessLost() {
        synchronized(lock) {
            if (first.isCompleted) return
            lostAt = now()
            first.complete(null)
        }
    }

    override fun close() = forget(this)

    override fun toString(): String = "ListenerWatch($news)"
}
