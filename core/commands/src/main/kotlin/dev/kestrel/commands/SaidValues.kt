package dev.kestrel.commands

import dev.kestrel.commands.text.Normalizer
import java.time.LocalTime

/**
 * The numbers, the times of day and the durations that a request says, however it says them: "half past seven", "7:30 pm"
 * and "19:30", "90 seconds" and "a minute and a half". It reads the owner's words for a check of whether he said a value,
 * so where his words leave a time open, it gives only what they say: "7" alone is 7:00 and never 19:00. Each value comes
 * with the [words] that say it, so that the check also knows which words are left. Of Serbian it reads digits, the units
 * of time and the parts of the day.
 */
class SaidValues(text: String) {
    /** A [value] and the indices of the [SaidValues.words] that say it. */
    class Said<T>(val value: T, val words: Set<Int>)

    val words: List<String> = words(text)

    /** Each number, by the longest words that say it. */
    val numbers: List<Said<Int>> = each(::number)

    val times: List<Said<LocalTime>> = each(::clock).flatMap { said -> said.value.onDay().map { Said(it, said.words + partOfDay(it)) } }

    /** Each duration, in seconds. */
    val durations: List<Said<Int>> = each(::duration)

    private class Read<T>(val value: T, val end: Int)

    // What [read] finds from each word on that no earlier find took.
    private fun <T> each(read: (Int) -> Read<T>?): List<Said<T>> = buildList {
        var at = 0
        while (at < words.size) {
            val found = read(at)
            if (found != null) add(Said(found.value, (at until found.end).toSet()))
            at = found?.end ?: (at + 1)
        }
    }

    private fun partOfDay(time: LocalTime): Set<Int> =
        words.indices.filterTo(mutableSetOf()) { (time.hour < 12 && words[it] in MORNING) || ((time.hour >= 12 || time.hour == 0) && words[it] in EVENING) }

    // The hour as said, with its minute, before the words for the part of the day count; [exact] when those say no more.
    private class Clock(val hour: Int, val minute: Int, val exact: Boolean = false)

    private fun number(at: Int): Read<Int>? = (minOf(MOST_WORDS, words.size - at) downTo 1).firstNotNullOfOrNull { count ->
        SpokenNumbers.number(words.subList(at, at + count))?.takeIf { words[at] != "number" }?.let { Read(it, at + count) }
    }

    private fun clock(at: Int): Read<Clock>? = hands(at)?.let { if (words.getOrNull(it.end) == "oclock") Read(it.value, it.end + 1) else it }

    private fun hands(at: Int): Read<Clock>? {
        NAMED[words[at]]?.let { return Read(it, at + 1) }
        val from = if (words[at] == "a" && words.getOrNull(at + 1) == "quarter") at + 1 else at
        val part = PARTS[words[from]]?.let { Read(it, from + 1) } ?: number(from)
        if (part != null && part.value in 1..59) {
            val sign = if (words.getOrNull(part.end) in MINUTES) part.end + 1 else part.end
            val hour = number(sign + 1)
            if (hour != null && hour.value in 0..23) {
                if (words[sign] in AFTER) return Read(Clock(hour.value, part.value), hour.end)
                if (words[sign] in BEFORE) return Read(Clock((hour.value + 23) % 24, 60 - part.value), hour.end)
            }
        }
        val hour = number(at) ?: return null
        val run = words[at].takeIf { it.length in 3..4 && hour.end == at + 1 && it.all(Char::isDigit) }
        if (run != null && hour.value / 100 < 24 && hour.value % 100 < 60) return Read(Clock(hour.value / 100, hour.value % 100), hour.end)
        if (hour.value !in 0..23 || words.getOrNull(hour.end) in UNITS) return null
        val next = words.getOrNull(hour.end)
        val minute = if (next == "oh" || next == "o") number(hour.end + 1)?.takeIf { it.value in 1..9 } else number(hour.end)?.takeIf { it.value in 10..59 || next == "00" || next?.length == 2 }
        if (minute != null && minute.value < 60 && words.getOrNull(minute.end) !in UNITS) return Read(Clock(hour.value, minute.value), minute.end)
        return Read(Clock(hour.value, 0), hour.end)
    }

    private fun Clock.onDay(): Set<LocalTime> {
        if (exact || hour !in 1..12) return setOf(LocalTime.of(hour, minute))
        val morning = words.any { it in MORNING }
        val evening = words.any { it in EVENING }
        if (!morning && !evening) return setOf(LocalTime.of(hour, minute))
        return buildSet {
            if (morning || (hour == 12 && "night" in words)) add(LocalTime.of(hour % 12, minute))
            if (evening) add(LocalTime.of(hour % 12 + 12, minute))
        }
    }

    // Amounts of ever smaller units in a row are one duration: "1 hour and 30 minutes".
    private fun duration(at: Int): Read<Int>? {
        var read = amount(at) ?: return null
        var total = read.value.first
        while (true) {
            val next = amount(if (words.getOrNull(read.end) == "and") read.end + 1 else read.end) ?: break
            if (next.value.second >= read.value.second) break
            total += next.value.first
            read = next
        }
        return Read(total, read.end)
    }

    // The seconds of an amount of one unit, and that unit's seconds.
    private fun amount(at: Int): Read<Pair<Int, Int>>? {
        val word = words.getOrNull(at) ?: return null
        var end = at + 1
        var quarters = when (word) {
            "a", "an" -> if (words.getOrNull(end) == "quarter") 1.also { end++ } else 4
            "half" -> 2
            "quarter" -> 1
            else -> number(at)?.let { read -> (read.value * 4).also { end = read.end } } ?: return null
        }
        fun half() {
            if (words.subList(minOf(end, words.size), minOf(end + 3, words.size)) == listOf("and", "a", "half")) {
                quarters += 2
                end += 3
            }
        }
        half()
        while (words.getOrNull(end) == "a" || words.getOrNull(end) == "an" || words.getOrNull(end) == "of") end++
        val unit = SECONDS[words.getOrNull(end)] ?: return null
        end++
        half()
        return Read(quarters * unit / 4 to unit, end)
    }

    companion object {
        /** The folded words of [text], with a number apart from the letters that are written to it: "7pm" and "7 p.m." are "7 pm". */
        fun words(text: String): List<String> = Normalizer.words(text.replace(GLUED, "$1 $2").replace(DOTTED, "$1m"))

        private const val MOST_WORDS = 5
        private val DOTTED = Regex("\\b([ap])\\.? ?m\\b", RegexOption.IGNORE_CASE)
        private val GLUED = Regex("([0-9])(\\p{L})")
        private val NAMED = mapOf("noon" to 12, "midday" to 12, "midnight" to 0).mapValues { (_, hour) -> Clock(hour, 0, exact = true) }
        private val PARTS = mapOf("half" to 30, "quarter" to 15)
        private val AFTER = setOf("past", "after")
        private val BEFORE = setOf("to", "before", "till")
        private val MINUTES = setOf("minute", "minutes", "min", "mins", "minut", "minuta", "minuti")
        private val MORNING = setOf("am", "morning", "ujutru", "ujutro")
        private val EVENING = setOf("pm", "afternoon", "evening", "night", "tonight", "popodne", "uvece", "veceras")
        private val SECONDS = listOf(1 to setOf("second", "seconds", "sec", "secs", "sekund", "sekunda", "sekunde", "sekundi"), 60 to MINUTES, 3_600 to setOf("hour", "hours", "hr", "hrs", "sat", "sata", "sati"))
            .flatMap { (seconds, names) -> names.map { it to seconds } }.toMap()
        private val UNITS = SECONDS.keys + setOf("percent", "th", "st", "nd", "rd")
    }
}
