package dev.kestrel.app.debug

import android.os.Bundle
import dev.kestrel.app.AppGraph
import dev.kestrel.app.debug.TestHooks.HookError
import dev.kestrel.app.orchestrator.OfferNote
import dev.kestrel.privacy.logs.ActivityEvent
import dev.kestrel.privacy.logs.ActivityKind
import dev.kestrel.privacy.logs.LogEntry
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeParseException
import java.time.temporal.IsoFields
import java.util.Locale

/**
 * The "Ask Kestrel?" offer's notes of one ISO-8601 [week] (`yyyy-Www`, by week-based year), with each [OfferNote]'s count
 * in [counts], 0 for a note that the week does not have.
 */
internal data class WeekCounts(val week: String, val counts: Map<OfferNote, Int>)

/**
 * The offer's counts by week (main spec 22.7.4's "Counts"; plan 8I, Task 6): the activity log's notes whose text is exactly
 * one of [OfferNote]'s, the one list of the offer's notes, counted per ISO week of a zone that the caller gives, so that a
 * JVM test needs no time zone of its own.
 */
internal object OfferWeeks {
    private val BY_TEXT = OfferNote.entries.associateBy { it.text }

    /** The offer's notes of one page of the activity log, with their times; every other entry is left out. */
    fun notes(entries: List<LogEntry<ActivityEvent>>): List<Pair<Instant, OfferNote>> =
        entries.mapNotNull { entry ->
            BY_TEXT[entry.event.text]?.takeIf { entry.event.kind == ActivityKind.NOTE }?.let { Instant.ofEpochMilli(entry.timestampMillis) to it }
        }

    /** [notes] counted per ISO week of [zone], the weeks in their order. */
    fun count(notes: List<Pair<Instant, OfferNote>>, zone: ZoneId): List<WeekCounts> =
        notes.groupBy({ week(it.first, zone) }, { it.second }).toSortedMap().map { (week, inWeek) -> WeekCounts(week, tally(inWeek)) }

    /** The hook's answer: `weeks=<week>:<counts>,…|none total=<counts>`, each `<counts>` in [OfferNote]'s order; counts and weeks only. */
    fun answer(weeks: List<WeekCounts>): String {
        val listed = if (weeks.isEmpty()) NONE else weeks.joinToString(",") { "${it.week}:${columns(it.counts)}" }
        val total = OfferNote.entries.associateWith { note -> weeks.sumOf { it.counts.getValue(note) } }
        return "weeks=$listed total=${columns(total)}"
    }

    private fun tally(notes: List<OfferNote>): Map<OfferNote, Int> = OfferNote.entries.associateWith { note -> notes.count { it == note } }

    private fun columns(counts: Map<OfferNote, Int>): String = OfferNote.entries.joinToString("/") { counts.getValue(it).toString() }

    private fun week(at: Instant, zone: ZoneId): String {
        val date = at.atZone(zone)
        return String.format(Locale.ROOT, "%04d-W%02d", date.get(IsoFields.WEEK_BASED_YEAR), date.get(IsoFields.WEEK_OF_WEEK_BASED_YEAR))
    }

    private const val NONE = "none"
}

/**
 * The hook `OFFER_COUNTS [--es since <ISO-8601 instant>]` (plan 8I, Task 6): the offer's notes in the activity log, all of
 * them or from `since` on, counted by [OfferWeeks] in the device's zone. [activityFrom] reads the log from an instant on, a
 * page at a time ([dev.kestrel.privacy.logs.LogStore.activityFrom]), and each page is folded into the notes' times and
 * kinds as it arrives, so that the hook never holds more than one page of the log, which can be tens of megabytes. Only
 * counts leave the phone, never a note's time or another entry: the activity log is the owner's.
 */
internal class OfferHooks(
    private val activityFrom: suspend (fromMillis: Long, page: suspend (List<LogEntry<ActivityEvent>>) -> Unit) -> Unit,
    private val zone: () -> ZoneId,
) {
    suspend fun run(command: String, extras: Bundle): String = when (command) {
        "OFFER_COUNTS" -> answer(extras.getString(EXTRA_SINCE))
        else -> throw HookError("unknown command '$command'")
    }

    /** The answer for the notes from [since], an ISO-8601 instant, on, or for all of them when it is null. */
    suspend fun answer(since: String?): String {
        val fromMillis = since?.let(::instant)?.toEpochMilli() ?: Long.MIN_VALUE
        val notes = mutableListOf<Pair<Instant, OfferNote>>()
        activityFrom(fromMillis) { page -> notes += OfferWeeks.notes(page) }
        return OfferWeeks.answer(OfferWeeks.count(notes, zone()))
    }

    private fun instant(text: String): Instant = try {
        Instant.parse(text)
    } catch (e: DateTimeParseException) {
        throw HookError("add --es since with an ISO-8601 instant, such as 2026-12-07T10:00:00Z")
    }

    companion object {
        val COMMANDS = setOf("OFFER_COUNTS")
        private const val EXTRA_SINCE = "since"

        fun of(graph: AppGraph): OfferHooks = OfferHooks(graph.logs::activityFrom, ZoneId::systemDefault)
    }
}
