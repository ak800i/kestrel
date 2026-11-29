package dev.kestrel.commands.text

import java.text.Normalizer as Unicode
import java.util.Locale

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
            // (NFD) letter folds as its composed form.
            var next = text.offsetByCodePoints(index, 1)
            while (next < text.length && isMark(text.codePointAt(next))) next = text.offsetByCodePoints(next, 1)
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

    private fun isMark(codePoint: Int): Boolean {
        val type = Character.getType(codePoint)
        return type == Character.NON_SPACING_MARK.toInt() || type == Character.ENCLOSING_MARK.toInt() ||
            type == Character.COMBINING_SPACING_MARK.toInt()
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
     * Whether [codePoint] is a hidden character, which never reaches a model (spec 9.6 and 11.3): a control character
     * other than the tab and the line breaks, a format character (Unicode's Cf: the zero-width characters U+200B to
     * U+200D, U+2060 and U+FEFF, the bidirectional controls U+061C, U+200E, U+200F, U+202A to U+202E and U+2066 to
     * U+2069, the soft hyphen, the Unicode tags), a private-use character, and datamarking's [DATAMARK]. This is the one
     * set: the quoting deletes these characters from untrusted text before the redactor reads it, the escaping of screen
     * text deletes them, and the fold deletes them, so that every rule that compares a text, and the redactor, read it as
     * the model does. A hidden character is never [isSpace].
     */
    fun isHidden(codePoint: Int): Boolean =
        codePoint < 0x20 && codePoint != '\t'.code && codePoint != '\n'.code && codePoint != '\r'.code ||
            codePoint in 0x7F..0x9F || Character.getType(codePoint) == Character.FORMAT.toInt() ||
            codePoint in 0xE0000..0xE007F || codePoint in 0xE000..0xF8FF || codePoint >= 0xF0000 || codePoint == DATAMARK.code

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
     * Whether [char] separates words as a space does: whitespace, a space character, or a blank that Unicode counts as a
     * letter or a symbol but that shows as an empty space (the Hangul fillers and the Braille blank), and never an
     * [isHidden] character. This is the one set of separators: the fold reads each as a space, datamarking marks each,
     * and the redactor reads each as a space between a secret's groups ([withPlainSpaces]).
     */
    fun isSpace(char: Char): Boolean =
        !isHidden(char.code) && (Character.isWhitespace(char) || Character.isSpaceChar(char) || char in BLANKS)

    /** [text] with every [isSpace] separator as a plain space, which keeps every index of [text]. */
    fun withPlainSpaces(text: String): String = buildString(text.length) {
        for (char in text) append(if (isSpace(char)) ' ' else char)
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
