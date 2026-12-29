package dev.kestrel.app.conversation.screen

import dev.kestrel.conversation.model.ConversationId
import dev.kestrel.conversation.store.ConversationSummary
import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.ZoneId
import java.time.ZonedDateTime

/** The list of past conversations (design 9.5 of sub-project 7): which conversations it holds, and what a row says. */
class PastListTest {
    private val zone = ZoneId.of("Europe/Belgrade")
    private val now = ZonedDateTime.of(2026, 11, 20, 18, 4, 0, 0, zone).toInstant().toEpochMilli()

    private fun summary(id: Char, lastWall: Long, request: String?, commands: Int = 1) =
        ConversationSummary(ConversationId(id.toString().repeat(32)), openedAtWall = lastWall - 60_000, lastWall = lastWall, commands = commands, firstRequest = request)

    @Test
    fun theListHoldsTheConversationsWithinRetentionNewestFirstAndWhileTheSearchHasWordsOnlyTheMatchingOnes() {
        val expired = summary('a', now - 31 * DAY, "Open Viber")
        val older = summary('b', now - 2 * DAY, "Read my latest SMS")
        val newer = summary('c', now - DAY, "Find the restaurant Mila sent me")
        val since = now - 30 * DAY

        assertEquals(listOf(newer.id, older.id), PastList.rows(listOf(older, expired, newer), since, null).map { it.id })
        assertEquals(listOf(older.id), PastList.rows(listOf(older, expired, newer), since, setOf(older.id, expired.id)).map { it.id })
        assertEquals(emptyList<PastRow>(), PastList.rows(listOf(older, newer), since, emptySet()))
    }

    @Test
    fun theListStandsUnderItsDaysWithTheYearOnlyWhereItIsAnother() {
        fun days(vararg walls: Long) = PastList.days(PastList.rows(walls.mapIndexed { index, wall -> summary('a' + index, wall, null) }, 0, null), zone, now).map { it.title to it.rows.size }

        // 18:04 on the 20th: 19 hours ago was yesterday, though less than a day has passed.
        assertEquals(listOf("Today" to 2, "Yesterday" to 1, "Friday, 13 November" to 1), days(now, now - 18 * HOUR, now - 19 * HOUR, now - 7 * DAY))
        assertEquals(listOf("Wednesday, 31 December 2025" to 1), days(ZonedDateTime.of(2025, 12, 31, 12, 0, 0, 0, zone).toInstant().toEpochMilli()))
    }

    @Test
    fun aRowHasItsFirstRequestAsTheIndexCutItAndItsNumberOfCommands() {
        // The index keeps a first request cut at 80 characters (plan 7B's PastIndex.FIRST_REQUEST); the list cuts nothing more.
        val cut = "Find the restaurant that Mila sent me last week, and book a table for four on…"
        val rows = PastList.rows(listOf(summary('a', now, cut, commands = 3), summary('b', now - 1, null)), 0, null)

        assertEquals(cut, rows[0].request)
        assertEquals(3, rows[0].commands)
        assertEquals("", rows[1].request)
    }

    private companion object {
        const val HOUR = 60L * 60 * 1000
        const val DAY = 24 * HOUR
    }
}
