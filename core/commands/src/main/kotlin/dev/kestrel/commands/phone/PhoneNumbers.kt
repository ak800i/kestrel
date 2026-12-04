package dev.kestrel.commands.phone

import dev.kestrel.commands.text.Normalizer
import java.util.Locale

/**
 * Phone numbers in speech and on the screen (design spec, section 13.6). Nothing here keeps or prints a number.
 */
object PhoneNumbers {
    private val TOKEN = Regex("""[+*#]|\p{L}+|[0-9]+""")
    private val DIGIT_WORDS = mapOf(
        "zero" to '0', "oh" to '0', "one" to '1', "two" to '2', "three" to '3', "four" to '4', "five" to '5', "six" to '6',
        "seven" to '7', "eight" to '8', "nine" to '9',
    )

    // An optional "+", then digits with spaces, dashes, dots, slashes or brackets between them, not inside a word or a
    // number. Serbian numbers are often written as 064/123-45-67.
    private val CANDIDATE = Regex("""(?<![\p{L}\p{N}+])\+?[\d(][\d \u00A0\-./()]*\d(?![\p{L}\p{N}])""")

    private const val DAY = """(?:0?[1-9]|[12]\d|3[01])"""
    private const val MONTH = """(?:0?[1-9]|1[0-2])"""
    private const val YEAR = """(?:\d{2}|\d{4})"""

    // A date such as 17.11.2026, 17. 11. 2026., 2026-11-17, 17/11/26 or 11/17/26, also with a time or words after it.
    private val DATE =
        Regex("""(?:$DAY[./-] ?$MONTH[./-] ?$YEAR|$MONTH[./-]$DAY[./-]$YEAR|\d{4}[./-]$MONTH[./-]$DAY)\.?(?:[ \u00A0].*)?""")

    // A group of 1 or 2 digits that does not start with "0", and the spaces after it, before more digits: after a word, such a
    // group is no part of a phone number ("Room 12 064 123 4567"), while one that starts with "0" begins it
    // ("Tél 06 12 34 56 78"), and one after "+" never matches.
    private val LEADING_GROUP = Regex("""^[1-9]\d?[ \u00A0]+(?=[\d(])""")

    // An amount such as 1.250.000, and a decimal such as a coordinate's 44.812345.
    private val THOUSANDS = Regex("""[1-9]\d{0,2}(?:\.\d{3})+""")
    private val DECIMAL = Regex("""\d{1,3}\.\d{4,}""")
    private val COMMA_AFTER = Regex(""",\d""")

    // The words of a stored number that make a pause or a wait.
    private val EXTENSION = setOf("extension", "ext", "x", "p")
    private val WAIT = setOf("w")
    private const val SEPARATORS = "./()"

    /** Numbers shorter than this are emergency and short codes, which Kestrel never calls itself. */
    const val SHORTEST_AUTO_DIAL = 5

    /**
     * The number that [text] says, as "+", digits, "*" and "#", or null when [text] says anything else. Digits and digit
     * words count, "plus" is "+" at the start, "star" is "*", "hash" and "pound" are "#"; spaces, dashes and other
     * separators are ignored. A digit of another script than ASCII's makes [text] no number.
     */
    fun digits(text: String): String? {
        // A digit of another script is refused, not skipped, so that no other number comes out of the text.
        if (text.any { it.isDigit() && it !in '0'..'9' }) return null
        val number = StringBuilder()
        for (token in TOKEN.findAll(text.lowercase()).map { it.value }) {
            when {
                token[0].isDigit() -> number.append(token)
                token == "+" || token == "plus" -> if (number.isEmpty()) number.append('+') else return null
                token == "*" || token == "star" -> number.append('*')
                token == "#" || token == "hash" || token == "pound" -> number.append('#')
                token in DIGIT_WORDS -> number.append(DIGIT_WORDS.getValue(token))
                else -> return null
            }
        }
        return number.toString().takeIf { it.any(Char::isDigit) }
    }

    /**
     * Where [text] shows phone numbers: an optional "+", then 6 to 15 digits with spaces, dashes, dots, slashes or brackets
     * between them. Dates such as "17.11.2026", "17. 11. 2026." and "17/11/26", also with a time after them, are skipped,
     * and so are amounts and coordinates, whose dots and commas separate thousands or decimals ("1.250.000,00",
     * "44.812345"). A group of 1 or 2 digits right after a word, such as "Room 12" before a number, is no part of it,
     * unless it starts with "0" or "+", as the first pair of "Tél 06 12 34 56 78" does.
     */
    fun find(text: String): List<IntRange> = CANDIDATE.findAll(text).mapNotNull { match ->
        var range = match.range
        if (followsWord(text, range.first)) {
            LEADING_GROUP.find(match.value)?.let { range = range.first + it.value.length..range.last }
        }
        val value = text.substring(range)
        range.takeIf { value.count(Char::isDigit) in 6..15 && !DATE.matches(value) && !amount(text, range, value) }
    }.toList()

    // Whether the last character before [start], after any spaces, is a letter.
    private fun followsWord(text: String, start: Int): Boolean = text.substring(0, start).trimEnd().lastOrNull()?.isLetter() == true

    // Thousands groups after a first group that does not start with 0, a decimal, or digits that a decimal comma follows or
    // a thousands comma comes before.
    private fun amount(text: String, range: IntRange, value: String): Boolean =
        THOUSANDS.matches(value) || DECIMAL.matches(value) || COMMA_AFTER.matchesAt(text, range.last + 1) ||
            (range.first >= 2 && text[range.first - 1] == ',' && text[range.first - 2].isDigit())

    /**
     * A number as Android's call path reads it (spec 8.7), in ASCII only: digits, a leading "+", "*" and "#", and a pause
     * (",") or a wait (";") before the digits that the phone app sends after the call has started. This is the one reading
     * of a number that Kestrel dials or checks, a contact's stored number and a number that the screen shows alike. A
     * decimal digit of any script becomes its ASCII digit ([Normalizer.asciiDigit]), and a full-width "＋", "＊" or "＃" its
     * ASCII sign; spaces ([Normalizer.isSpace]), hidden characters ([Normalizer.isHidden], such as bidirectional marks and
     * zero-width spaces), dashes of any kind, the minus sign, dots, slashes and brackets are separators and go, and a
     * combining mark ([Normalizer.isMark], such as the keycap of "1\uFE0F\u20E3" or the underline U+0332) after a digit, a
     * sign or a separator belongs to it, as Telecom reads it, while a mark at the start or after a letter, "," or ";" makes
     * no number. An
     * extension ("ext.", "x") and the letter "p" become a pause, and "w" a wait, so that the phone app dials the main number
     * and sends the rest itself. Null for anything else, such as the letters of a word, a ":" or another sign, so that
     * "08:15", "17 Nov" and "Ana 112" are no number, and Kestrel never turns them into one.
     */
    fun dialable(stored: String): String? {
        val number = StringBuilder()
        // Whether the last character that was read is a digit, a sign or a separator, whose marks belong to it (the one rule
        // of Normalizer.isMark, as the plain form and the fold read a mark).
        var marked = false
        var index = 0
        while (index < stored.length) {
            val point = Normalizer.halfWidth(stored.codePointAt(index))
            val size = Character.charCount(stored.codePointAt(index))
            val digit = Normalizer.asciiDigit(point)
            val sign = point == '+'.code || point == '*'.code || point == '#'.code
            when {
                Normalizer.isHidden(point) -> Unit
                Normalizer.isMark(point) -> if (!marked) return null
                isSeparator(point) -> Unit
                digit != null -> number.append(digit)
                Character.isLetter(point) -> {
                    val word = StringBuilder()
                    var end = index
                    while (end < stored.length && isWordLetter(Normalizer.halfWidth(stored.codePointAt(end)))) {
                        word.appendCodePoint(Normalizer.halfWidth(stored.codePointAt(end)))
                        end = stored.offsetByCodePoints(end, 1)
                    }
                    when (word.toString().lowercase(Locale.ROOT)) {
                        in EXTENSION -> if (number.isNotEmpty()) number.append(',') else return null
                        in WAIT -> if (number.isNotEmpty()) number.append(';') else return null
                        else -> return null
                    }
                    index = end
                    marked = false
                    continue
                }
                point == '+'.code -> if (number.isEmpty()) number.append('+') else return null
                point == '*'.code || point == '#'.code -> number.appendCodePoint(point)
                point == ','.code -> if (number.isNotEmpty()) number.append(',') else return null
                point == ';'.code -> if (number.isNotEmpty()) number.append(';') else return null
                else -> return null
            }
            if (!Normalizer.isHidden(point) && !Normalizer.isMark(point)) marked = digit != null || sign || isSeparator(point)
            index += size
        }
        return number.toString().takeIf { text -> text.any { it in '0'..'9' } }
    }

    // A letter of a word in a stored number: a letter that is neither hidden nor a blank, such as a Hangul filler.
    private fun isWordLetter(point: Int): Boolean =
        Character.isLetter(point) && !Normalizer.isHidden(point) && !(point <= 0xFFFF && Normalizer.isSpace(point.toChar()))

    // A separator in a number: a space, a dash ([Normalizer.isDash]), or one of ". / ( )".
    private fun isSeparator(point: Int): Boolean =
        (point <= 0xFFFF && (Normalizer.isSpace(point.toChar()) || point.toChar() in SEPARATORS)) || Normalizer.isDash(point)

    /** The number that the phone app dials first: [digits] before a pause or a wait. */
    fun mainNumber(digits: String): String = digits.substringBefore(',').substringBefore(';')

    /**
     * Whether Kestrel may press Call for [digits] itself: digits with at most a leading "+", a pause or a wait, and at least
     * [SHORTEST_AUTO_DIAL] digits before the pause, so that no emergency or short code qualifies, and no "*" or "#", which
     * codes that change the phone's settings use. The caller also asks Android whether the main number is an emergency
     * number.
     */
    fun mayAutoDial(digits: String): Boolean =
        digits.all { it in '0'..'9' || it == '+' || it == ',' || it == ';' } &&
            mainNumber(digits).count { it in '0'..'9' } >= SHORTEST_AUTO_DIAL
}
