package dev.kestrel.app.conversation.screen

import dev.kestrel.conversation.ConversationTexts
import dev.kestrel.conversation.model.ConversationId
import dev.kestrel.conversation.store.ConversationSummary
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/** One past conversation in the list (design 9.5 of sub-project 7): when it was last used, its first request and its number of commands. */
internal data class PastRow(val id: ConversationId, val atWall: Long, val request: String, val commands: Int) {
    override fun toString(): String = "PastRow(commands=$commands, request=${request.length} chars)"
}

/** The conversations of one day under its [title]. */
internal data class PastDay(val title: String, val rows: List<PastRow>)

/** Which past conversations the list holds, and what each row says (design 9.5 of sub-project 7). */
internal object PastList {
    /**
     * The rows for [summaries], the closed conversations: those whose last change is at or after [sinceWall] (within
     * retention), the newest change first, and, while the search field holds words that count, only those in [matching].
     * A row's time is that of its last change, by which the list is ordered; its request is the first request as the index
     * keeps it, already cut at 80 characters.
     */
    fun rows(summaries: List<ConversationSummary>, sinceWall: Long, matching: Set<ConversationId>?): List<PastRow> =
        summaries
            .filter { it.lastWall >= sinceWall && (matching == null || it.id in matching) }
            .sortedByDescending { it.lastWall }
            .map { PastRow(it.id, it.lastWall, it.firstRequest.orEmpty(), it.commands) }

    /**
     * [rows] by their days in [zone], in their order: "Today", "Yesterday", "Friday, 27 November", and with the year when it is
     * not that of [nowWall].
     */
    fun days(rows: List<PastRow>, zone: ZoneId, nowWall: Long): List<PastDay> =
        rows.groupBy { day(it.atWall, zone) }.values.map { own -> PastDay(dayTitle(own.first().atWall, zone, nowWall), own) }

    /** The title of the day of [wall], as [days] words it, also for the pages of the logs. */
    fun dayTitle(wall: Long, zone: ZoneId, nowWall: Long): String {
        val day = day(wall, zone)
        val today = day(nowWall, zone)
        return when {
            day == today -> "Today"
            day == today.minusDays(1) -> "Yesterday"
            day.year == today.year -> ConversationTexts.day(wall, zone)
            else -> ConversationTexts.date(wall, zone)
        }
    }

    fun day(wall: Long, zone: ZoneId): LocalDate = Instant.ofEpochMilli(wall).atZone(zone).toLocalDate()
}
