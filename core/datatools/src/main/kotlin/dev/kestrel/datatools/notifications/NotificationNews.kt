package dev.kestrel.datatools.notifications

import dev.kestrel.agent.port.NotificationWanted
import dev.kestrel.commands.text.Normalizer

/**
 * Which notification ends the wait of a task for one that fits [wanted] (main spec 11.7): one new message, whose own sender
 * and own words both fit. New means that it was sent after the watch [began], by its own time, and that no notification
 * has shown it before. Apps post a notification again for many reasons: a messenger when another chat gets a message or one
 * is read, a mail app its unread mail in a new bundle, a download at every step.
 *
 * A messenger gives its messages with their senders, and then its title and preview decide nothing. Every other
 * notification is one message, whose title is the only place that names a sender, as mail does; one that names the person
 * only in its text is [Found.Unsure]. Its text is new when it has not shown it yet, or again after it had gone and with a
 * later time of its app's. Work that goes on ([NotificationFacts.ongoing]) never counts, so a download counts once it is
 * finished, also when its app gives that notification the time at which the download began. Pure, for the JVM tests; it keeps
 * the texts only while a task waits.
 */
internal class NotificationNews(showing: List<NotificationFacts>, private val wanted: NotificationWanted, began: Long, private val closed: (String) -> Boolean) {
    private class Shown {
        val texts = mutableSetOf<List<Any?>>()
        var time = 0L
        var gone = false
        var inProgress = false
    }

    /** What a posted notification is for the task. */
    sealed interface Found {
        /** It fits: [news] is the new message alone, or the notification that is one message itself. */
        class Fits(val news: NotificationFacts) : Found {
            override fun toString(): String = "Fits($news)"
        }

        /** It names the wanted person, but not as its sender. */
        data object Unsure : Found
    }

    private val since = began - CLOCKS_DIFFER_MILLIS
    private val messages = mutableSetOf<Pair<String, NotificationMessage>>()
    private val shown = mutableMapOf<String, Shown>()

    /** Whether one that fits showed as the watch began. */
    val there: Boolean = showing.count { look(it, oldToo = true) is Found.Fits } > 0

    /** [facts] was posted or updated: what it is for the task; null when nothing new in it fits. */
    fun posted(facts: NotificationFacts): Found? = look(facts, oldToo = false)

    /** The notification with [key] went away. */
    fun removed(key: String) {
        shown[key]?.gone = true
    }

    private fun look(facts: NotificationFacts, oldToo: Boolean): Found? {
        if (closed(facts.packageName)) return null
        val found = if (facts.messages.isNotEmpty()) message(facts, oldToo) else whole(facts, oldToo)
        return found.takeIf { wanted.packageName == null || facts.packageName == wanted.packageName }
    }

    // The first new message that fits, without anything else that its notification shows. The owner's own have no sender.
    private fun message(facts: NotificationFacts, oldToo: Boolean): Found? {
        val fits = facts.messages.filter { messages.add(facts.packageName to it) }.firstOrNull { message ->
            val sent = message.time.takeIf { it > 0 } ?: facts.postTime
            !message.sender.isNullOrBlank() && (oldToo || sent >= since) &&
                holds(listOf(message.sender), wanted.from) && holds(listOf(message.text), wanted.words)
        }
        return fits?.let { Found.Fits(facts.copy(title = null, messages = listOf(it), bigText = null, textLines = emptyList(), text = null, subText = null)) }
    }

    private fun whole(facts: NotificationFacts, oldToo: Boolean): Found? {
        val before = shown.getOrPut(facts.key) { Shown() }
        val finished = before.inProgress && !before.gone
        before.inProgress = facts.ongoing
        if (facts.ongoing) {
            before.gone = false
            return null
        }
        val again = before.gone && facts.time > before.time
        before.gone = false
        before.time = facts.time
        val texts = listOf(facts.title, facts.text, facts.bigText, facts.subText) + facts.textLines
        if (!before.texts.add(texts) && !again) return null
        // A completed download may keep the time at which it started.
        val old = (facts.time.takeIf { it > 0 } ?: facts.postTime) < since && !(finished && wanted.from == null)
        return when {
            (old && !oldToo) || !holds(texts, wanted.words) -> null
            holds(listOf(facts.title), wanted.from) -> Found.Fits(facts)
            holds(texts, wanted.from) -> Found.Unsure
            else -> null
        }
    }

    // Every word of [wanted], in any order and without regard to case, script or diacritics, as Kestrel compares all names.
    private fun holds(texts: List<String?>, wanted: String?): Boolean {
        if (wanted == null) return true
        val words = Normalizer.words(wanted)
        val all = texts.filterNotNull()
        return if (words.isEmpty()) all.any { wanted.trim() in it } else all.flatMapTo(mutableSetOf(), Normalizer::words).containsAll(words)
    }

    override fun toString(): String = "NotificationNews($wanted, shown=${shown.size})"

    private companion object {
        /** How far the sender's clock, or a messenger's server's, may be behind the phone's. */
        const val CLOCKS_DIFFER_MILLIS = 30_000L
    }
}
