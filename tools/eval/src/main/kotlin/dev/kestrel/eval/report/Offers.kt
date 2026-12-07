package dev.kestrel.eval.report

import dev.kestrel.eval.hook.HookAnswer
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.nio.file.Files
import java.nio.file.Path

/** The "Ask Kestrel?" offer's five counts (main spec 22.7.4 and 22.7.2's ends), in the order of Kestrel's `OfferNote`. */
@Serializable
data class OfferCounts(val shown: Int, val accepted: Int, val dismissed: Int, val ended: Int, val timedOut: Int) {
    operator fun plus(other: OfferCounts) =
        OfferCounts(shown + other.shown, accepted + other.accepted, dismissed + other.dismissed, ended + other.ended, timedOut + other.timedOut)

    /** The counts as the console prints them, by their fixed names. */
    val words: String get() = "shown=$shown accepted=$accepted dismissed=$dismissed ended=$ended timedOut=$timedOut"

    companion object {
        val ZERO = OfferCounts(0, 0, 0, 0, 0)
        private val FORM = Regex("(\\d+)/(\\d+)/(\\d+)/(\\d+)/(\\d+)")

        /** The counts of the hook's `<shown>/<accepted>/<dismissed>/<ended>/<timedOut>`, or null in another form. */
        fun parse(text: String): OfferCounts? = FORM.matchEntire(text)?.groupValues?.drop(1)?.map { it.toIntOrNull() ?: return null }
            ?.let { (shown, accepted, dismissed, ended, timedOut) -> OfferCounts(shown, accepted, dismissed, ended, timedOut) }
    }
}

/** One ISO-8601 week of the device's zone (`yyyy-Www`) with its counts. */
@Serializable
data class WeekOffers(val week: String, val counts: OfferCounts)

/**
 * `offers.json` (plan 8I, Task 6): the offer's counts of kestrel-api37's scripted runs by week, from [since] on (null for
 * every note that the activity log keeps), their [total], and the Kestrel build that answered them; counts and week words
 * only, never a note's time or another entry of the owner's log.
 */
@Serializable
data class OffersRecord(val since: String?, val weeks: List<WeekOffers>, val total: OfferCounts, val kestrel: KestrelBuild?) {
    fun write(folder: Path) {
        Files.createDirectories(folder)
        Files.writeString(folder.resolve(FILE), JSON.encodeToString(serializer(), this) + "\n")
    }

    companion object {
        const val FILE = "offers.json"
        private val JSON = Json { prettyPrint = true }
        private val WEEK = Regex("\\d{4}-W\\d{2}")

        /** The record in [folder]. */
        fun read(folder: Path): OffersRecord = JSON.decodeFromString(serializer(), Files.readString(folder.resolve(FILE)))

        /**
         * The record of `offer-counts`' [answer], `weeks=<week>:<counts>,…|none total=<counts>`, or null when the answer is in
         * another form, or its total is not the sum of its weeks, as from a build without the hook.
         */
        fun of(answer: HookAnswer, since: String?, kestrel: KestrelBuild?): OffersRecord? {
            val listed = answer["weeks"] ?: return null
            val total = answer["total"]?.let(OfferCounts::parse) ?: return null
            val weeks = if (listed == NONE) {
                emptyList()
            } else {
                listed.split(',').map { week ->
                    val name = week.substringBefore(':').takeIf(WEEK::matches) ?: return null
                    WeekOffers(name, OfferCounts.parse(week.substringAfter(':')) ?: return null)
                }
            }
            if (weeks.fold(OfferCounts.ZERO) { sum, week -> sum + week.counts } != total) return null
            return OffersRecord(since, weeks, total, kestrel)
        }

        private const val NONE = "none"
    }
}
