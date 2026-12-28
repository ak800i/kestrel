package dev.kestrel.agent.loop

import dev.kestrel.commands.SaidValues
import java.time.DayOfWeek
import java.time.Month

/**
 * What the owner hears of a `finish` that gives an exact answer (spec 11.4): the summary, and after it the answer in a
 * sentence of its own when neither the summary nor what Kestrel already said in the task gives it. The model decides what
 * the summary says and the completion audit is a model too, so only this keeps an answer from getting lost.
 *
 * An answer counts as given when its times, durations and numbers are there by their value ("half past seven" for 7:30,
 * "1,207" for 1207, "nineteen forty" for 1940) and its other words as they are, in any order. When in doubt it is told: to hear a thing
 * twice costs the owner less than not to hear it.
 */
internal object ToldAnswer {
    fun of(summary: String, answer: String, said: List<String>): String {
        if (Values((said + summary).joinToString("\n")).give(Values(answer))) return summary
        val before = summary.trimEnd().let { if (it.lastOrNull()?.isLetterOrDigit() == true) "$it." else it }
        val line = answer.lines().map(String::trim).filter(String::isNotEmpty).joinToString(", ").trimEnd('.')
        return "$before The answer is $line."
    }

    // A text by the values that it says. A time counts only when more than one word says it, since "7" can be anything.
    private class Values(text: String) {
        private val said = SaidValues(text.replace(DATE, ::spokenDate).replace(THOUSANDS, "").replace("%", " percent "))
        private val words = said.words.map { if (it in DATE_NAMES) it.take(SHORT_NAME) else it }
        private val times = said.times.filter { it.words.size > 1 }
        private val numbers = buildList {
            var at = 0
            while (at < said.numbers.size) {
                val number = joined(at)
                add(number)
                at = said.numbers.indexOfFirst { it.words.min() > number.words.max() }.takeIf { it >= 0 } ?: said.numbers.size
            }
        }

        fun give(answer: Values): Boolean {
            if (!answer.times.all { wanted -> times.any { it.value == wanted.value || (AM !in answer.words && wanted.value.hour in 1..11 && it.value == wanted.value.plusHours(12)) } }) return false
            if (!answer.said.durations.all { wanted -> said.durations.any { it.value == wanted.value } }) return false
            val timed = (answer.times.flatMap { it.words } + answer.said.durations.flatMap { it.words }).toSet()
            val counted = answer.numbers.filterNot { timed.containsAll(it.words) }
            // The hour of "half past seven" is no seven.
            val parts = times.filter { it.value.minute != 0 }
            val heard = numbers.filterNot { number -> parts.any { it.words.size > number.words.size && it.words.containsAll(number.words) } }.map { it.value }.toSet()
            if (!counted.all { it.value in heard }) return false
            val left = answer.words.filterIndexed { index, _ -> index !in timed && counted.none { index in it.words } }
            val telling = left.filterNot { it in FILLERS }.ifEmpty { if (timed.isEmpty() && counted.isEmpty()) left else emptyList() }
            return words.containsAll(telling)
        }

        // The number at [at] with the ones after it that it is said with: "one thousand two hundred", "nineteen forty".
        private fun joined(at: Int): SaidValues.Said<Int> {
            val number = said.numbers[at]
            val next = number.words.max() + 1
            fun from(word: Int) = said.numbers.getOrNull(at + 1)?.takeIf { it.words.min() == word }
            if (words.getOrNull(next) == "thousand" && number.value in 1..999) {
                val rest = from(if (words.getOrNull(next + 1) == "and") next + 2 else next + 1)?.takeIf { it.value < 1000 }
                return SaidValues.Said(number.value * 1000 + (rest?.value ?: 0), number.words + next + rest?.words.orEmpty())
            }
            val years = from(next)?.takeIf { spelled(number) && spelled(it) && number.value in 10..99 && it.value in 10..99 } ?: return number
            return SaidValues.Said(number.value * 100 + years.value, number.words + years.words)
        }

        private fun spelled(number: SaidValues.Said<Int>): Boolean = number.words.all { index -> words[index].all(Char::isLetter) }
    }

    private const val AM = "am"
    private const val SHORT_NAME = 3
    private val DATE = Regex("\\b\\d{4}-(0[1-9]|1[0-2])-(\\d{2})\\b")
    private val THOUSANDS = Regex("(?<=\\b\\d{1,3}(,\\d{3}){0,3}),(?=\\d{3}(\\D|$))")
    private val DATE_NAMES = (Month.entries.map { it.name } + DayOfWeek.entries.map { it.name }).map(String::lowercase).toSet()
    private val FILLERS = setOf("a", "an", "the", "is", "are", "it", "its", "at", "on", "in", "of", "and", "to", "th", "st", "nd", "rd", "oclock")

    // The year of a date is left out, because nobody says it of a day that is near.
    private fun spokenDate(date: MatchResult): String = "${date.groupValues[2].toInt()} ${Month.of(date.groupValues[1].toInt()).name}"
}
