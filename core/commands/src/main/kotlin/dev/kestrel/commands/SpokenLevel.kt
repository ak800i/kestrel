package dev.kestrel.commands

/**
 * A level that the owner said for a volume or a slider, up to the word [end]: "max", "to the minimum", "at half", "50", "to
 * fifty percent". A bare number is a percentage too: the phone shows volumes and sliders without numbers, and their steps
 * differ. [placed]: the words say that it is a place, as "to 50" does. [number]: said as a number. [unit]: with "percent",
 * whose sign "%" the normaliser drops.
 */
internal class SpokenLevel private constructor(val percent: Int, val placed: Boolean, val end: Int, val number: Boolean = false, val unit: Boolean = false) {
    /** Whether a direction before it makes it an amount, as in "up 10 percent". */
    val amount: Boolean get() = number && !placed

    companion object {
        val ALL_THE_WAY = listOf("all", "the", "way")

        private val PLACES = setOf("to", "at", "on")
        private val ARTICLES = setOf("the", "a")
        private val NAMED = mapOf(
            "max" to 100, "maximum" to 100, "full" to 100, "highest" to 100, "min" to 0, "minimum" to 0, "lowest" to 0, "half" to 50,
        )

        // What the recogniser may write for "max", only right after "volume". Not "mix", which is as near to "min" and is a
        // word of its own beside "volume".
        private val MISHEARD_MAX = setOf("maxed", "macs")

        // The longest number of [SpokenNumbers]: "one hundred and twenty five".
        private const val LONGEST_NUMBER = 5

        /** The level that starts at the word [from] of [words], or null. */
        fun at(words: List<String>, from: Int): SpokenLevel? {
            val placed = words.getOrNull(from) in PLACES
            var start = from
            if (placed) {
                start++
                while (words.getOrNull(start) in ARTICLES) start++
            }
            val word = words.getOrNull(start) ?: return null
            if (word == "halfway") return SpokenLevel(50, placed = true, start + 1)
            if (word == "half" && words.getOrNull(start + 1) == "way") return SpokenLevel(50, placed = true, start + 2)
            NAMED[word]?.let { return SpokenLevel(it, placed, start + 1) }
            if (word in MISHEARD_MAX && words.getOrNull(start - 1) == "volume") return SpokenLevel(100, placed, start + 1)
            val (number, end) = numberAt(words, start) ?: return null
            val unit = when {
                words.getOrNull(end) == "percent" -> 1
                words.getOrNull(end) == "per" && words.getOrNull(end + 1) == "cent" -> 2
                else -> 0
            }
            return SpokenLevel(number, placed, end + unit, number = true, unit = unit > 0)
        }

        // The longest number that starts at the word [start], and the index after it: "50", "twenty five", "hundred" after "a".
        private fun numberAt(words: List<String>, start: Int): Pair<Int, Int>? {
            if (words[start] == "number") return null
            for (end in minOf(words.size, start + LONGEST_NUMBER) downTo start + 1) {
                SpokenNumbers.number(words.subList(start, end))?.let { return it to end }
            }
            return if (words[start] == "hundred") 100 to start + 1 else null
        }
    }
}
