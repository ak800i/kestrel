package dev.kestrel.datatools.notifications

import dev.kestrel.agent.port.NotificationWanted
import dev.kestrel.commands.text.Normalizer

/**
 * Which notification is new for a task that waits for one that fits [wanted] (main spec 11.7). Apps post a notification
 * again for many reasons: a messenger when another chat gets a message or one is read, a download at every step. So what
 * counts is a text that the notification has not shown since the watch began with those [showing] then: for a messenger a
 * message that is new and not the owner's own, for every other app a text that is new, or the same one again after it had
 * gone and with a later time of its app's. Work that goes on ([NotificationFacts.ongoing]) never counts, so a download counts
 * once it is finished. Pure, for the JVM tests; it keeps the texts only while a task waits.
 */
internal class NotificationNews(showing: List<NotificationFacts>, private val wanted: NotificationWanted, private val closed: (String) -> Boolean) {
    private class Shown {
        val messages = mutableSetOf<NotificationMessage>()
        val texts = mutableSetOf<List<Any?>>()
        var time = 0L
        var gone = false
    }

    private val shown = mutableMapOf<String, Shown>()

    /** Whether one that fits showed as the watch began. */
    val there: Boolean = showing.count { posted(it) != null } > 0

    /** [facts] was posted or updated: what is new in it, when that fits, else null. */
    fun posted(facts: NotificationFacts): NotificationFacts? {
        // Its progress is no text of the finished work, so nothing of it is kept.
        if (facts.ongoing || closed(facts.packageName)) return null
        val before = shown.getOrPut(facts.key) { Shown() }
        val again = before.gone && facts.time > before.time
        before.gone = false
        before.time = facts.time
        if (facts.messages.isNotEmpty()) {
            val new = facts.messages.filter { before.messages.add(it) && !it.sender.isNullOrBlank() }
            return if (new.isEmpty()) null else fitting(facts.copy(messages = new))
        }
        val new = before.texts.add(listOf(facts.title, facts.text, facts.bigText, facts.textLines, facts.subText))
        return if (new || again) fitting(facts) else null
    }

    /** The notification with [key] went away. */
    fun removed(key: String) {
        shown[key]?.gone = true
    }

    private fun fitting(facts: NotificationFacts): NotificationFacts? {
        if (wanted.packageName != null && facts.packageName != wanted.packageName) return null
        val written = wanted.from?.let { from(facts, it) ?: return null } ?: facts
        val texts = listOf(written.appLabel, written.title, written.text, written.bigText, written.subText) + written.textLines + written.messages.flatMap { listOf(it.sender, it.text) }
        return written.takeIf { wanted.words?.let { holds(texts, it) } != false }
    }

    // What [name] wrote. A messenger names who writes; a chat with one person can name him only in its title. In any other
    // notification, such as an e-mail's, the name can stand anywhere, and the model judges what it reads.
    private fun from(facts: NotificationFacts, name: String): NotificationFacts? {
        if (facts.messages.isEmpty()) return facts.takeIf { holds(listOf(it.title, it.text, it.bigText, it.subText) + it.textLines, name) }
        val his = facts.messages.filter { holds(listOf(it.sender), name) }
        return if (his.isNotEmpty()) facts.copy(messages = his) else facts.takeIf { !it.group && holds(listOf(it.title), name) }
    }

    // Every word of [wanted], in any order and without regard to case, script or diacritics, as Kestrel compares all names.
    private fun holds(texts: List<String?>, wanted: String): Boolean {
        val words = Normalizer.words(wanted)
        val all = texts.filterNotNull()
        return if (words.isEmpty()) all.any { wanted.trim() in it } else all.flatMapTo(mutableSetOf(), Normalizer::words).containsAll(words)
    }

    override fun toString(): String = "NotificationNews($wanted, shown=${shown.size})"
}
