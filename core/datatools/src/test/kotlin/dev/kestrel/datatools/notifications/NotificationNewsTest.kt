package dev.kestrel.datatools.notifications

import dev.kestrel.agent.port.NotificationWanted
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** What counts as a new notification for a task that waits for one (main spec 11.7), as real apps post, update and repost theirs. */
class NotificationNewsTest {
    private val viber = "com.viber.voip"
    private val chrome = "com.android.chrome"

    private fun chat(vararg messages: NotificationMessage, title: String = "Ana Petrović", group: Boolean = false, key: String = "chat") =
        NotificationFacts(viber, "Viber", 0, title, messages.toList(), null, emptyList(), messages.lastOrNull()?.text, null, key = key, group = group)

    private fun ana(text: String, time: Long) = NotificationMessage("Ana", text, time)

    private fun plain(title: String?, text: String?, app: String = chrome, key: String = "n", time: Long = 0, ongoing: Boolean = false) =
        NotificationFacts(app, "App", 0, title, emptyList(), null, emptyList(), text, null, key = key, time = time, ongoing = ongoing)

    private fun news(vararg showing: NotificationFacts, app: String? = null, from: String? = null, words: String? = null) =
        NotificationNews(showing.toList(), NotificationWanted(app, from, words)) { it == "rs.bank" || it == "dev.kestrel" }

    // A messenger posts its chat again with each message, and all chats when one of them changes.
    @Test
    fun onlyANewMessageOfThatPersonCountsAndOnlyItIsRead() {
        val old = ana("hi", 1)
        val news = news(chat(old), from = "Ana")
        assertTrue(news.there)
        assertNull("posted again", news.posted(chat(old)))
        news.removed("chat")
        assertNull("taken away and posted again", news.posted(chat(old)))
        assertNull("his own answer", news.posted(chat(old, NotificationMessage(null, "ok", 2))))

        val came = news.posted(chat(old, NotificationMessage(null, "ok", 2), ana("I'm late", 3)))
        assertEquals(listOf(ana("I'm late", 3)), came?.messages)
        assertNotNull("the same words again are a new message", news.posted(chat(ana("I'm late", 4))))
    }

    @Test
    fun aGroupsMessageCountsForItsWriterOnly() {
        val news = news(from = "ana")
        val mila = NotificationMessage("Mila", "Ana is here", 1)
        assertNull(news.posted(chat(mila, title = "Ana's birthday", group = true)))
        assertEquals(listOf(ana("yes", 2)), news.posted(chat(mila, ana("yes", 2), title = "Ana's birthday", group = true))?.messages)
        assertNotNull("a chat that names the person only in its title", news.posted(chat(NotificationMessage("+381 60 000", "hello", 3), title = "Ana Petrović", key = "other")))
    }

    // Case, script and diacritics do not matter, as in every name that Kestrel compares.
    @Test
    fun aNameIsFoundInAnyScriptAndInAnAppThatNamesNoWriter() {
        assertNotNull(news(from = "Petrovic").posted(plain("Ана Петровић", "Ручак?", app = "com.google.android.gm")))
        assertNotNull(news(from = "Ana").posted(plain("2 new messages", "Ana: lunch?")))
        assertNull(news(from = "Ana").posted(plain("Banana", "Anatomy")))
    }

    // Every step of a download updates its notification; only the end is what he waits for.
    @Test
    fun aDownloadCountsOnceItIsFinished() {
        val news = news(plain("report.pdf", "10%", ongoing = true), app = chrome)
        assertFalse(news.there)
        assertNull(news.posted(plain("report.pdf", "50%", ongoing = true)))
        assertEquals("Download complete", news.posted(plain("report.pdf", "Download complete"))?.text)
    }

    @Test
    fun theSameTextCountsAgainOnlyAfterItHadGone() {
        val bell = plain("Front door", "Someone is at the door", time = 10)
        val news = news(bell, app = chrome)
        assertNull("an update", news.posted(bell.copy(time = 20)))
        news.removed("n")
        assertNull("the old one, posted again", news.posted(bell.copy(time = 20)))
        news.removed("n")
        assertNotNull("rung again", news.posted(bell.copy(time = 30)))
    }

    @Test
    fun theAppAndTheWordsMustFitAndClosedAppsNeverDo() {
        val news = news(app = chrome, words = "boarding gate")
        assertNull(news.posted(plain("Boarding", "Flight JU 380")))
        assertNull(news.posted(plain("Boarding", "Gate 4", app = viber, key = "v")))
        assertNotNull(news.posted(plain("Boarding", "Gate 4")))
        val any = news(words = "code")
        assertNull(any.posted(plain("Bank", "Your code", app = "rs.bank", key = "b")))
        assertNull(any.posted(plain("Kestrel", "A code task", app = "dev.kestrel", key = "k")))
    }
}
