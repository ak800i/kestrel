package dev.kestrel.commands.text

import java.util.Locale
import java.text.Normalizer as Unicode

/**
 * Folds every text that Kestrel compares into one form (design spec, section 9.6): spoken words, screen labels, app
 * names and contact names. It lowercases, writes Cyrillic in Latin letters, removes diacritics, deletes apostrophes and
 * every [isHidden] character (those that never reach a model, datamarking's [DATAMARK] among them), and turns every
 * [isSpace] blank and every other character that is not a letter or a digit into a space, with single spaces between
 * words. "Okay" and "O.K." become the word "ok". It is also the one place of the character sets that the safety rules
 * share: the hidden characters, the separators, and the reading of a decimal digit of any script ([asciiDigit]).
 */
object Normalizer {
    fun normalize(text: String): String = withOffsets(text).text

    fun words(text: String): List<String> = normalize(text).split(' ').filter { it.isNotEmpty() }

    /** The folded text, with the range of [text] that each folded character came from. */
    fun withOffsets(text: String): Folded {
        val folded = StringBuilder()
        val starts = ArrayList<Int>()
        val ends = ArrayList<Int>()
        var space = false
        var lastEnd = 0
        var index = 0
        while (index < text.length) {
            // A hidden character goes as a whole code point, because a tag or a supplementary private-use character is
            // a surrogate pair, whose halves would each read as a separator.
            if (isHidden(text.codePointAt(index))) {
                index = text.offsetByCodePoints(index, 1)
                continue
            }
            // A letter folds together with the combining marks after it, so that its range covers them and a decomposed
            // (NFD) letter folds as its composed form. A hidden mark, such as a variation selector, is no part of it: the
            // check above deletes it as a whole code point.
            var next = text.offsetByCodePoints(index, 1)
            while (next < text.length && isMark(text.codePointAt(next)) && !isHidden(text.codePointAt(next))) next = text.offsetByCodePoints(next, 1)
            for (char in fold(transliterate(text.substring(index, next)))) {
                if (char in APOSTROPHES) continue
                if (!char.isLetterOrDigit() || isSpace(char)) {
                    space = true
                    continue
                }
                if (space && folded.isNotEmpty()) {
                    folded.append(' ')
                    starts += lastEnd
                    ends += index
                }
                space = false
                folded.append(char)
                starts += index
                ends += next
                lastEnd = next
            }
            index = next
        }
        return okay(text, Folded(folded.toString(), starts.toIntArray(), ends.toIntArray()))
    }

    // The recogniser writes "okay" where a screen says "OK" or "O.K.": all three fold to the word "ok", which keeps the
    // offsets of the whole original word.
    private fun okay(original: String, folded: Folded): Folded {
        val text = StringBuilder()
        val starts = ArrayList<Int>()
        val ends = ArrayList<Int>()
        val words = folded.words
        var index = 0
        while (index < words.size) {
            val range = words[index]
            val word = folded.text.substring(range)
            val next = words.getOrNull(index + 1)
            val dotted = word == "o" && next != null && folded.text.substring(next) == "k" &&
                original.substring(folded.ends[range.first], folded.starts[next.first]) == "."
            if (text.isNotEmpty()) {
                // The space keeps the offsets of the separators before the word.
                text.append(' ')
                starts += folded.starts[range.first - 1]
                ends += folded.ends[range.first - 1]
            }
            when {
                dotted || word == "okay" -> {
                    val last = if (dotted) next.last else range.last
                    text.append("ok")
                    starts += folded.starts[range.first]
                    ends += folded.ends[range.first]
                    starts += folded.starts[if (dotted) last else range.first + 1]
                    ends += folded.ends[last]
                }
                else -> for (position in range) {
                    text.append(folded.text[position])
                    starts += folded.starts[position]
                    ends += folded.ends[position]
                }
            }
            index += if (dotted) 2 else 1
        }
        return Folded(text.toString(), starts.toIntArray(), ends.toIntArray())
    }

    /**
     * [text] composed (NFC) and in lower case, with Cyrillic letters written in Latin ones that may still carry
     * diacritics. Composing first makes a decomposed "й" or "č" the letter that the table and the phonetic key know.
     */
    internal fun transliterate(text: String): String = buildString {
        for (char in Unicode.normalize(text, Unicode.Form.NFC).lowercase(Locale.ROOT)) append(CYRILLIC[char] ?: char)
    }

    /** [text] without diacritics, with the explicit rules first. Apostrophes and separators stay. */
    internal fun fold(text: String): String = buildString {
        for (char in text) append(folded(char))
    }

    // One character: its explicit rule, or else its base letters without their marks. A base letter other than [char]
    // goes through the Cyrillic table and the fold again, so that "ѐ" folds as "е" does and "ǿ" as "ø", and a folded
    // word folds to itself.
    private fun folded(char: Char): String {
        EXPLICIT[char]?.let { return it }
        return buildString {
            for (part in Unicode.normalize(char.toString(), Unicode.Form.NFD)) {
                when {
                    isMark(part.code) -> Unit
                    part == char -> append(part)
                    else -> append(fold(transliterate(part.toString())))
                }
            }
        }
    }

    /**
     * Whether [codePoint] is a combining mark (Unicode's Mn, Mc and Me, such as an accent, the underline U+0332 or the
     * keycap U+20E3 of "4\uFE0F\u20E3"). This is the one rule for a mark: it belongs to the character before it, so the
     * fold folds it with that character, the plain form ([plain]) adds it to that character, and a number reads a digit
     * with its marks as the digit ([dev.kestrel.commands.phone.PhoneNumbers.dialable]), as Telecom does.
     */
    fun isMark(codePoint: Int): Boolean {
        val type = Character.getType(codePoint)
        return type == Character.NON_SPACING_MARK.toInt() || type == Character.ENCLOSING_MARK.toInt() ||
            type == Character.COMBINING_SPACING_MARK.toInt()
    }

    /**
     * Whether the character at [index] of [text] is part of a combining mark ([isMark]), also either half of a
     * supplementary one, such as U+1D165, for the rules that walk a text by `Char` (the editing commands' words).
     */
    fun isMarkAt(text: CharSequence, index: Int): Boolean {
        val pair = Character.isLowSurrogate(text[index]) && index > 0 && Character.isHighSurrogate(text[index - 1])
        return isMark(Character.codePointAt(text, if (pair) index - 1 else index))
    }

    /** The apostrophes that the fold deletes, so that "can't" stays one word; a host's reading of the owner's words shares them. */
    val APOSTROPHES: Set<Char> = setOf('\'', '\u2019', '\u2018', '\u02BC')

    /**
     * Datamarking's mark, U+02C6 MODIFIER LETTER CIRCUMFLEX ACCENT (design D13 of sub-project 6). The agent writes it in
     * place of the spaces of untrusted text. It is [isHidden]: a source's own is deleted before the redactor and the model
     * read the text, so a model reads "S\u02C6end" on a screen as "Send", and so does the fold.
     */
    const val DATAMARK: Char = '\u02C6'

    /**
     * Whether [codePoint] is a hidden character, which renders as nothing and never reaches a model (spec 9.6 and 11.3):
     * a control character other than the tab and the [isLineBreak] characters; a format character (Unicode's Cf: the
     * zero-width characters, the bidirectional controls, the soft hyphen, the tags); every other default-ignorable code
     * point of Unicode ([DEFAULT_IGNORABLE]: the combining grapheme joiner, the variation selectors and the others), but
     * the Hangul fillers, which show as blanks ([isSpace]); a private-use character; and datamarking's [DATAMARK]. This
     * is the one set: the quoting deletes these characters from untrusted text before the redactor reads it, the escaping
     * of screen text deletes them, and the fold deletes them, so that every rule that compares a text, and the redactor,
     * read it as the model does. A hidden character is never [isSpace].
     */
    fun isHidden(codePoint: Int): Boolean =
        (codePoint < 0x20 && codePoint != '\t'.code && !isLineBreak(codePoint)) || codePoint in 0x7F..0x9F ||
            Character.getType(codePoint) == Character.FORMAT.toInt() || DEFAULT_IGNORABLE.any { codePoint in it } ||
            codePoint in 0xE000..0xF8FF || codePoint >= 0xF0000 || codePoint == DATAMARK.code

    /**
     * Unicode's Default_Ignorable_Code_Point ranges (DerivedCoreProperties.txt) that are not format characters (Cf) and
     * not the Hangul fillers U+115F, U+1160, U+3164 and U+FFA0: the combining grapheme joiner, the Khmer inherent vowels,
     * the Mongolian variation selectors and vowel separator, U+2065, the variation selectors, U+FFF0 to U+FFF8, and the
     * tags' block with the supplementary variation selectors.
     */
    private val DEFAULT_IGNORABLE = listOf(
        0x034F..0x034F, 0x17B4..0x17B5, 0x180B..0x180F, 0x2065..0x2065, 0xFE00..0xFE0F, 0xFFF0..0xFFF8, 0xE0000..0xE0FFF,
    )

    /**
     * Whether [codePoint] breaks a line: LF, CR, U+2028 and U+2029, which the escaping of screen text writes as `\n`, so
     * that the model reads two lines. A line break is [isSpace] for words, but never a gap inside a number ([plain]).
     */
    fun isLineBreak(codePoint: Int): Boolean =
        codePoint == '\n'.code || codePoint == '\r'.code || codePoint == 0x2028 || codePoint == 0x2029

    /**
     * How many characters of [text] the line break that starts at [index] takes: 2 for CR LF, which is one line break,
     * 1 for any other [isLineBreak] character, and 0 when none starts there. The escaping of screen text and the plain
     * form read line breaks by it, so that both read CR LF as one.
     */
    fun lineBreakAt(text: CharSequence, index: Int): Int = when {
        index >= text.length || !isLineBreak(text[index].code) -> 0
        text[index] == '\r' && text.getOrNull(index + 1) == '\n' -> 2
        else -> 1
    }

    /**
     * [text]'s lines, split at every line break of [lineBreakAt] (CR LF as one): the one line rule for a text that the
     * model reads, so that a line that the model would read as its own is never left inside another (plan 8C). As
     * Kotlin's `lines()`, a text that ends with a line break ends with an empty line.
     */
    fun lines(text: CharSequence): List<String> {
        val lines = mutableListOf<String>()
        var start = 0
        var index = 0
        while (index < text.length) {
            val width = lineBreakAt(text, index)
            if (width == 0) {
                index++
            } else {
                lines += text.substring(start, index)
                index += width
                start = index
            }
        }
        lines += text.substring(start)
        return lines
    }

    /**
     * Whether [codePoint] is a dash: Unicode's dash punctuation (Pd, such as "-", the non-breaking hyphen U+2011 and the
     * en dash U+2013) or the minus sign U+2212. This is the one set of dashes, which a phone number and a secret's groups
     * both read.
     */
    fun isDash(codePoint: Int): Boolean =
        Character.getType(codePoint) == Character.DASH_PUNCTUATION.toInt() || codePoint == 0x2212

    /** The ASCII character of a full-width form (U+FF01 to U+FF5E, such as "＊" and "１"); any other code point as it is. */
    fun halfWidth(codePoint: Int): Int = if (codePoint in 0xFF01..0xFF5E) codePoint - 0xFEE0 else codePoint

    /** [text] without its [isHidden] characters: the text as a model reads it. */
    fun visible(text: String): String {
        if (text.none { isHidden(it.code) || it.isSurrogate() }) return text
        val out = StringBuilder(text.length)
        var index = 0
        while (index < text.length) {
            val point = text.codePointAt(index)
            if (!isHidden(point)) out.appendCodePoint(point)
            index += Character.charCount(point)
        }
        return out.toString()
    }

    /**
     * Whether [char] separates words as a space does: whitespace (also a line break), a space character, or a blank that
     * Unicode counts as a letter or a symbol but that shows as an empty space (the Hangul fillers and the Braille blank),
     * and never an [isHidden] character. This is the one set of separators: the fold reads each as a space, datamarking
     * marks each, and the redactor reads each as a gap between a secret's groups ([plain]).
     */
    fun isSpace(char: Char): Boolean =
        !isHidden(char.code) && (Character.isWhitespace(char) || Character.isSpaceChar(char) || char in BLANKS)

    /**
     * [text] as the redactor's patterns read it: without its [isHidden] characters, every line break ([lineBreakAt], CR LF
     * as one) as "\n", every other [isSpace] separator as " ", every [isDash] as "-", every decimal digit of any script as
     * its ASCII digit ([asciiDigit], once for every secret rule), every full-width form as its ASCII character
     * ([halfWidth]), and every [isMark] as a part of the character before it, which adds no character of its own. [Plain.source] maps a range of it back to [text]: a
     * character's range covers its marks, and a supplementary character's two halves share one range.
     */
    fun plain(text: String): Plain {
        val out = StringBuilder(text.length)
        val starts = ArrayList<Int>(text.length)
        val ends = ArrayList<Int>(text.length)
        // The first plain character of the last code point that was written, whose range a mark after it extends.
        var last = -1
        var index = 0
        while (index < text.length) {
            val point = text.codePointAt(index)
            val lineBreak = lineBreakAt(text, index)
            val next = index + if (lineBreak > 0) lineBreak else Character.charCount(point)
            when {
                isHidden(point) -> Unit
                isMark(point) && last >= 0 -> for (at in last until ends.size) ends[at] = next
                else -> {
                    last = out.length
                    when {
                        lineBreak > 0 -> out.append('\n')
                        point <= 0xFFFF && isSpace(point.toChar()) -> out.append(' ')
                        isDash(point) -> out.append('-')
                        else -> asciiDigit(point)?.let { out.append(it) } ?: out.appendCodePoint(halfWidth(point))
                    }
                    while (starts.size < out.length) {
                        starts += index
                        ends += next
                    }
                }
            }
            index = next
        }
        return Plain(out.toString(), starts.toIntArray(), ends.toIntArray())
    }

    /**
     * The ASCII digit '0' to '9' of [codePoint] when it is a decimal digit of any script ("١", "۱", "１" are "1"), as
     * Android's call path reads it (`Character.digit`); null for every other character. It never depends on a regex's
     * `\d`, which matches only ASCII digits on the JVM but every script's on Android.
     */
    fun asciiDigit(codePoint: Int): Char? =
        if (Character.getType(codePoint) == Character.DECIMAL_DIGIT_NUMBER.toInt()) '0' + Character.digit(codePoint, 10) else null

    private val BLANKS = setOf('\u115F', '\u1160', '\u2800', '\u3164', '\uFFA0')

    private val EXPLICIT = mapOf('đ' to "dj", 'ł' to "l", 'ø' to "o", 'æ' to "ae", 'œ' to "oe", 'ß' to "ss")

    // The Serbian table, then the Russian and Ukrainian letters that it lacks. The hard and soft signs disappear.
    private val CYRILLIC = mapOf(
        'а' to "a", 'б' to "b", 'в' to "v", 'г' to "g", 'д' to "d", 'ђ' to "đ", 'е' to "e", 'ж' to "ž", 'з' to "z",
        'и' to "i", 'ј' to "j", 'к' to "k", 'л' to "l", 'љ' to "lj", 'м' to "m", 'н' to "n", 'њ' to "nj", 'о' to "o",
        'п' to "p", 'р' to "r", 'с' to "s", 'т' to "t", 'ћ' to "ć", 'у' to "u", 'ф' to "f", 'х' to "h", 'ц' to "c",
        'ч' to "č", 'џ' to "dž", 'ш' to "š",
        'й' to "j", 'ё' to "e", 'э' to "e", 'ю' to "ju", 'я' to "ja", 'ы' to "y", 'щ' to "šč", 'ъ' to "", 'ь' to "",
        'є' to "je", 'ї' to "ji", 'і' to "i", 'ґ' to "g",
    )
}

/**
 * A text in the redactor's form ([Normalizer.plain]). Its character `i` came from the original characters `starts[i]
 * until ends[i]`.
 */
class Plain(val text: String, private val starts: IntArray, private val ends: IntArray) {
    /** The range of the original text that made the characters [range] of [text], hidden characters inside it included. */
    fun source(range: IntRange): IntRange = starts[range.first] until ends[range.last]

    override fun toString() = "Plain(${text.length} characters)"
}

/**
 * A folded text. The folded character `i` came from the original characters `starts[i] until ends[i]`; a space came
 * from the separators between two words.
 */
class Folded(val text: String, val starts: IntArray, val ends: IntArray) {
    /** Each word's range in [text]. */
    val words: List<IntRange> = buildList {
        var start = -1
        for (index in 0..text.length) {
            val letter = index < text.length && text[index] != ' '
            if (letter && start < 0) start = index
            if (!letter && start >= 0) {
                add(start until index)
                start = -1
            }
        }
    }

    /**
     * The range of the original text that made the folded characters `from until to`, with `from <= to`. An empty range
     * (`from == to`) gives the empty range where folded character `from` starts, or after the last folded character when
     * `from` is the length of [text] (at 0 when there is none).
     */
    fun source(from: Int, to: Int): IntRange {
        require(from in 0..to && to <= text.length) { "No folded characters $from until $to of ${text.length}" }
        if (from < to) return starts[from] until ends[to - 1]
        val at = if (from < text.length) starts[from] else ends.lastOrNull() ?: 0
        return at until at
    }

    /**
     * The range of the original text that made the words `fromWord until toWord`, with `fromWord <= toWord`. An empty range
     * (`fromWord == toWord`) gives the empty range where word `fromWord` starts, or after the last word when `fromWord` is
     * the number of [words].
     */
    fun span(fromWord: Int, toWord: Int): IntRange {
        require(fromWord in 0..toWord && toWord <= words.size) { "No words $fromWord until $toWord of ${words.size}" }
        if (fromWord == toWord) {
            val at = if (fromWord < words.size) words[fromWord].first else text.length
            return source(at, at)
        }
        return source(words[fromWord].first, words[toWord - 1].last + 1)
    }

    override fun toString() = "Folded(${text.length} characters, ${words.size} words)"
}
