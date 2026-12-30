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

    private fun chat(vararg messages: NotificationMessage, title: String = "Ana Petrović", key: String = "chat") =
        NotificationFacts(viber, "Viber", 0, title, messages.toList(), null, emptyList(), messages.lastOrNull()?.text, null, key = key)

    private fun ana(text: String, time: Long) = NotificationMessage("Ana", text, time)

    private fun plain(title: String?, text: String?, app: String = chrome, key: String = "n", time: Long = 0, ongoing: Boolean = false) =
        NotificationFacts(app, "App", 0, title, emptyList(), null, emptyList(), text, null, key = key, time = time, ongoing = ongoing)

    private fun news(vararg showing: NotificationFacts, app: String? = null, from: String? = null, words: String? = null, began: Long = 0) =
        NotificationNews(showing.toList(), NotificationWanted(app, from, words), began) { it == "rs.bank" || it == "dev.kestrel" }

    private fun NotificationNews.fits(facts: NotificationFacts): NotificationFacts? = (posted(facts) as? NotificationNews.Found.Fits)?.news

    // A messenger posts its chat again with each message, and all chats when one of them changes.
    @Test
    fun onlyANewMessageOfThatPersonCountsAndOnlyItIsRead() {
        val old = ana("hi", 1)
        val news = news(chat(old), from = "Ana")
        assertTrue(news.there)
        assertNull("posted again", news.fits(chat(old)))
        news.removed("chat")
        assertNull("taken away and posted again", news.fits(chat(old)))
        assertNull("his own answer", news.fits(chat(old, NotificationMessage(null, "ok", 2))))

        val came = news.fits(chat(old, NotificationMessage(null, "ok", 2), ana("I'm late", 3)))
        assertEquals(listOf(ana("I'm late", 3)), came?.messages)
        assertNotNull("the same words again are a new message", news.fits(chat(ana("I'm late", 4))))
    }

    @Test
    fun aGroupsMessageCountsForItsWriterOnly() {
        val news = news(from = "ana")
        val mila = NotificationMessage("Mila", "Ana is here", 1)
        assertNull(news.fits(chat(mila, title = "Trip with Ana")))
        assertEquals(listOf(ana("yes", 2)), news.fits(chat(mila, ana("yes", 2), title = "Trip with Ana"))?.messages)
        assertNull("a chat's title names nobody who writes", news.fits(chat(NotificationMessage("+381 60 000", "hello", 3), title = "Ana Petrović", key = "other")))
    }

    // Who writes and what is written must be the same message's, whatever the chat's title and preview say.
    @Test
    fun theSenderAndTheWordsMustBeOneMessages() {
        val news = news(from = "Ana", words = "gate")
        assertNull(news.fits(chat(ana("hello", 1), NotificationMessage("Mila", "gate 4", 2), title = "Ana at the gate")))

        val came = news.fits(chat(ana("hello", 1), NotificationMessage("Mila", "gate 4", 2), ana("wait", 3), ana("the gate is 7", 4), title = "Ana at the gate"))
        assertEquals(listOf(ana("the gate is 7", 4)), came?.messages)
        assertEquals("the model reads that message only", listOf(null, null, null, null), listOf(came?.title, came?.text, came?.bigText, came?.subText))
    }

    // A messenger may post its unread messages again in a new notification.
    @Test
    fun aMessageSentBeforeTheWaitNeverCountsWhateverNotificationHoldsIt() {
        val began = 10_000_000L
        val news = news(from = "Ana", began = began)
        assertNull(news.fits(chat(ana("an hour ago", began - 3_600_000), key = "bundle")))
        assertEquals("a small difference between two clocks", 1, news.fits(chat(ana("an hour ago", began - 3_600_000), ana("now", began - 10_000), key = "bundle"))?.messages?.size)
        assertNull("the same message in another notification", news.fits(chat(ana("now", began - 10_000), key = "again")))
    }

    // Mail names its sender in the title. A name in the text is what somebody wrote about her.
    @Test
    fun withoutMessagesOnlyTheTitleNamesTheSender() {
        val news = news(from = "Ana", app = "com.google.android.gm")
        assertEquals(NotificationNews.Found.Unsure, news.posted(plain("Travel news", "Ana recommends Lisbon", app = "com.google.android.gm")))
        assertNotNull(news.fits(plain("Ana Petrović", "Lunch?", app = "com.google.android.gm", key = "mail")))
    }

    // Case, script and diacritics do not matter, as in every name that Kestrel compares.
    @Test
    fun aNameIsFoundInAnyScript() {
        assertNotNull(news(from = "Petrovic").fits(plain("Ана Петровић", "Ручак?", app = "com.google.android.gm")))
        assertNull(news(from = "Ana").fits(plain("Banana", "Anatomy")))
    }

    // Every step of a download updates its notification; only the end is what he waits for.
    @Test
    fun aDownloadCountsOnceItIsFinished() {
        val news = news(plain("report.pdf", "10%", ongoing = true), app = chrome)
        assertFalse(news.there)
        assertNull(news.fits(plain("report.pdf", "50%", ongoing = true)))
        assertEquals("Download complete", news.fits(plain("report.pdf", "Download complete"))?.text)
    }

    // A mail app posts its unread mail in a new bundle with the mail's own time, and a download may keep the time at which it began.
    @Test
    fun anAppsOwnTimeMakesOldMailOldButNotAFinishedDownload() {
        val began = 10_000_000L
        val mail = news(from = "Ana", began = began)
        assertNull(mail.fits(plain("Ana", "Lunch?", time = began - 3_600_000)))
        assertNotNull(mail.fits(plain("Ana", "Now?", time = began + 1_000)))

        val download = news(app = chrome, began = began)
        assertNull(download.fits(plain("old.pdf", "Download complete", time = began - 3_600_000, key = "old")))
        assertNull("old messages stay old when a bundle changes", download.fits(plain("another.pdf", "Download complete", time = began - 3_500_000, key = "old")))
        assertNull(download.fits(plain("report.pdf", "50%", time = began - 60_000, ongoing = true)))
        assertNotNull(download.fits(plain("report.pdf", "Download complete", time = began - 60_000)))
    }

    @Test
    fun theSameTextCountsAgainOnlyAfterItHadGone() {
        val bell = plain("Front door", "Someone is at the door", time = 10)
        val news = news(bell, app = chrome)
        assertNull("an update", news.fits(bell.copy(time = 20)))
        news.removed("n")
        assertNull("the old one, posted again", news.fits(bell.copy(time = 20)))
        news.removed("n")
        assertNotNull("rung again", news.fits(bell.copy(time = 30)))
    }

    @Test
    fun theAppAndTheWordsMustFitAndClosedAppsNeverDo() {
        val news = news(app = chrome, words = "boarding gate")
        assertNull(news.fits(plain("Boarding", "Flight JU 380")))
        assertNull(news.fits(plain("Boarding", "Gate 4", app = viber, key = "v")))
        assertNotNull(news.fits(plain("Boarding", "Gate 4")))
        val any = news(words = "code")
        assertNull(any.fits(plain("Bank", "Your code", app = "rs.bank", key = "b")))
        assertNull(any.fits(plain("Kestrel", "A code task", app = "dev.kestrel", key = "k")))
    }
}
