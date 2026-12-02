package dev.kestrel.commands.text

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NormalizerTest {
    @Test
    fun lowercasesAndTurnsPunctuationIntoSingleSpaces() {
        assertEquals("tap send now", Normalizer.normalize("  Tap SEND, now!  "))
        assertEquals(listOf("scroll", "down"), Normalizer.words("Scroll\tdown."))
        assertEquals(emptyList<String>(), Normalizer.words(" ?! "))
    }

    @Test
    fun deletesApostrophesAsRequestsDoes() {
        assertEquals("dont stop", Normalizer.normalize("Don't stop"))
        assertEquals("dont stop", Normalizer.normalize("Don\u2019t stop"))
    }

    // Design D13 of sub-project 6: a model reads "S\u02C6end" on a screen as "Send", so the fold deletes the mark, and its
    // offsets still cover the whole word.
    @Test
    fun deletesDatamarkingsMarkInsideAWord() {
        assertEquals(listOf("send", "now"), Normalizer.words("S\u02C6end now"))
        val folded = Normalizer.withOffsets("S\u02C6end now")
        assertEquals(0 until 5, folded.span(0, 1))
    }

    @Test
    fun blanksThatShowAsSpacesSeparateWords() {
        for (blank in listOf('\u115F', '\u1160', '\u2800', '\u3164', '\uFFA0')) {
            assertEquals(listOf("send", "now"), Normalizer.words("Send${blank}now"))
        }
    }

    @Test
    fun everyDashAndTheNonBreakingHyphenSeparateWords() {
        for (dash in listOf("-", "\u2010", "\u2011", "\u2012", "\u2013", "\u2014")) {
            assertEquals("wi fi", Normalizer.normalize("Wi${dash}Fi"))
        }
    }

    @Test
    fun foldsDiacriticsWithTheExplicitRules() {
        assertEquals("cevapcici sargarepa zaba", Normalizer.normalize("Ćevapčići šargarepa žaba"))
        assertEquals("djordje", Normalizer.normalize("Đorđe"))
        assertEquals("strasse lodz aero oeuvre", Normalizer.normalize("Straße Łódź Ærø Œuvre"))
        assertEquals("cafe", Normalizer.normalize("Cafe\u0301"))
    }

    @Test
    fun transliteratesSerbianRussianAndUkrainianCyrillic() {
        assertEquals("djordje", Normalizer.normalize("Ђорђе"))
        assertEquals("ana petrovic", Normalizer.normalize("Ана Петровић"))
        assertEquals("ljubav njiva dzep", Normalizer.normalize("Љубав њива џеп"))
        assertEquals("scuka julja jasa", Normalizer.normalize("щука, Юля, Яша"))
        assertEquals("obekt", Normalizer.normalize("объект"))
        assertEquals("jevropa jizak", Normalizer.normalize("Європа їжак"))
        // Decomposed (NFD) letters fold as their composed forms: "и" with a breve is "й", "і" with a diaeresis is "ї".
        assertEquals("jovan jizak cafe", Normalizer.normalize("И\u0306ован і\u0308жак Cafe\u0301"))
    }

    @Test
    fun withOffsetsMapsEachFoldedCharacterToTheOriginalText() {
        val original = "Tap «Ђорђе», please"
        val folded = Normalizer.withOffsets(original)

        assertEquals("tap djordje please", folded.text)
        assertEquals(listOf(0..2, 4..10, 12..17), folded.words)
        // The two folded letters "dj" both come from "Ђ".
        assertEquals(5..5, folded.source(4, 6))
        assertEquals("Ђорђе", original.substring(folded.span(1, 2)))
        assertEquals("Ђорђе», please", original.substring(folded.span(1, 3)))
        assertFalse(folded.toString().contains("djordje"))
        // An empty range is empty in the original text too: where its first folded character or word starts, or after
        // the last one. Kotlin counts every two empty ranges as equal, so the checks compare the positions.
        assertEmptyAt(5, folded.source(4, 4))
        assertEmptyAt(5, folded.span(1, 1))
        assertEmptyAt(0, folded.span(0, 0))
        assertEmptyAt(19, folded.span(3, 3))
        assertEmptyAt(19, folded.source(18, 18))
        assertEquals("", original.substring(folded.span(3, 3)))
        assertEmptyAt(0, Normalizer.withOffsets(" ?! ").span(0, 0))
    }

    private fun assertEmptyAt(position: Int, range: IntRange) {
        assertEquals(position, range.first)
        assertEquals(position - 1, range.last)
    }

    @Test
    fun okayOkAndOKWithDotsAreTheSameWord() {
        assertEquals("ok tap ok", Normalizer.normalize("Okay, tap OK"))
        assertEquals("ok", Normalizer.normalize("O.K."))
        val original = "Okay, tap O.K."
        val folded = Normalizer.withOffsets(original)
        assertEquals("ok tap ok", folded.text)
        assertEquals("Okay", original.substring(folded.span(0, 1)))
        assertEquals("O.K", original.substring(folded.span(2, 3)))
        // Two letters with a space between them stay two words.
        assertEquals(listOf("o", "k"), Normalizer.words("O K"))
    }

    @Test
    fun withOffsetsKeepsTheRecognisersCaseAndInnerPunctuation() {
        val original = "type Hello, World!"
        val folded = Normalizer.withOffsets(original)

        assertEquals("Hello, World", original.substring(folded.span(1, 3)))
        // The combining marks after a letter belong to its word.
        val decomposed = "type Cafe\u0301 au lait"
        assertEquals("Cafe\u0301", decomposed.substring(Normalizer.withOffsets(decomposed).span(1, 2)))
        val cyrillic = "Ми\u0306 і\u0308"
        assertEquals("Ми\u0306", cyrillic.substring(Normalizer.withOffsets(cyrillic).span(0, 1)))
        assertEquals("і\u0308", cyrillic.substring(Normalizer.withOffsets(cyrillic).span(1, 2)))
    }

    // The search over past conversations keeps folded words and folds them again (plan 7B), and LabelMatcher.mayAccept is
    // exact only for words that fold to themselves.
    @Test
    fun everyFoldedWordFoldsToItself() {
        val letters = ((0x00C0..0x024F) + (0x0400..0x052F) + (0x1E00..0x1EFF))
            .filter { Character.isLetter(it) }
            .map { String(Character.toChars(it)) }
        val texts = listOf(
            "Нѐбо над Београдом", "Ѓорѓи ќе дојде", "Ў ӂ ӟ ӱ ӹ", "Đorđe, Čačak i Šabac", "Ǽsir Ǿre Œuvre straße",
            "Mi\u0306 i\u0308 й ё ї", "Grünewald façade naïve", "Љубав, Њиве, Џеп, Ћуприја",
        )
        for (text in letters + texts) {
            for (word in Normalizer.words(text)) assertEquals("$text: $word", listOf(word), Normalizer.words(word))
        }
        assertEquals(listOf("nebo"), Normalizer.words("Нѐбо"))
        assertEquals(listOf("gorgi", "ke"), Normalizer.words("Ѓорѓи ќе"))
    }

    // Review of plan 6C Task 1, I1: the fold deletes every hidden character, as the model never sees one, and a tag or a
    // supplementary private-use character goes as one code point; the offsets still cover the source.
    @Test
    fun theFoldDeletesEveryHiddenCharacterAsAWholeCodePoint() {
        val hidden = listOf(
            "\u02C6", "\u200B", "\u200C", "\u200D", "\u200E", "\u200F", "\u2060", "\uFEFF", "\u00AD", "\u061C", "\u202A",
            "\u202E", "\u2066", "\u2069", "\u0000", "\u0007", "\u000B", "\u000C", "\u001F", "\u007F", "\u0085", "\uE000",
            "\uF8FF", "\uDB40\uDC41", "\uDB40\uDC7F", "\uDB80\uDC00", "\uDBFF\uDFFD",
        )
        for (character in hidden) {
            val original = "Emer${character}gency call"
            val folded = Normalizer.withOffsets(original)

            assertEquals(character, listOf("emergency", "call"), Normalizer.words(original))
            assertEquals(character, original.substring(0, original.indexOf(" call")), original.substring(folded.span(0, 1)))
            assertTrue(character, Normalizer.isHidden(character.codePointAt(0)))
            assertFalse(character, character.length == 1 && Normalizer.isSpace(character[0]))
        }
        for (shown in listOf(' ', '\t', '\n', '\r', '\u2028', 'a', '1', '\u0300')) assertFalse("$shown", Normalizer.isHidden(shown.code))
        assertEquals("Emergency", Normalizer.visible("Em\u200Ber\uDB40\uDC41g\u02C6en\u202Ecy"))
    }

    // Re-check of the second safety fix, M1: every default-ignorable code point renders as nothing, so it is hidden, but
    // the Hangul fillers, which show as blanks, are separators.
    @Test
    fun everyDefaultIgnorableCodePointIsHiddenButTheBlanks() {
        val ignorable = listOf(0x034F, 0x17B4, 0x17B5, 0x180B, 0x180D, 0x180F, 0x2065, 0xFE00, 0xFE0F, 0xFFF0, 0xFFF8, 0xE0001, 0xE0100, 0xE01EF, 0xE0FFF)
        for (point in ignorable) {
            assertTrue(Integer.toHexString(point), Normalizer.isHidden(point))
            assertEquals(Integer.toHexString(point), listOf("4111"), Normalizer.words("41${String(Character.toChars(point))}11"))
        }
        for (blank in listOf('\u115F', '\u1160', '\u3164', '\uFFA0')) {
            assertFalse("$blank", Normalizer.isHidden(blank.code))
            assertTrue("$blank", Normalizer.isSpace(blank))
        }
    }

    // Review of plan 6C Task 1, M2, and the re-check of its fix, I1 and M4: one set of separators and one set of dashes,
    // which the redactor reads in the plain form, where a line break stays a line break.
    @Test
    fun thePlainFormHasOneSpaceOneLineBreakAndOneDashAndMapsBackToTheSource() {
        val separators = "\u00A0\u2002\u2003\u2007\u2009\u202F\u205F\u3000\u2800\u3164\u115F\u1160\uFFA0\t"
        assertTrue(separators.all(Normalizer::isSpace))
        assertEquals("a" + " ".repeat(separators.length) + "b", Normalizer.plain("a${separators}b").text)
        assertEquals("a\nb\nc\nd\ne", Normalizer.plain("a\nb\rc\u2028d\u2029e").text)
        assertEquals("1-2-3-4-5-6", Normalizer.plain("1-2\u20113\u20134\u22125\u20146").text)
        val source = "Card 41\u200B11\uFE0F 22"
        val plain = Normalizer.plain(source)
        assertEquals("Card 4111 22", plain.text)
        assertEquals("41\u200B11", source.substring(plain.source(5..8)))
        assertTrue(listOf('\n', '\r', '\u2028', '\u2029').all { Normalizer.isLineBreak(it.code) && Normalizer.isSpace(it) })
        assertFalse(Normalizer.isLineBreak(' '.code))
    }

    // Re-check of the third safety fix, M1 and M2: CR LF is one line break, as the escaping writes it, and a combining mark
    // belongs to the character before it, in the plain form and in the fold alike.
    @Test
    fun crLfIsOneLineBreakAndAMarkBelongsToItsCharacter() {
        val crLf = Normalizer.plain("a\r\nb\rc")
        assertEquals("a\nb\nc", crLf.text)
        assertEquals(1 until 3, crLf.source(1..1))
        assertEquals(listOf(2, 1, 0), listOf(Normalizer.lineBreakAt("\r\n", 0), Normalizer.lineBreakAt("\n", 0), Normalizer.lineBreakAt("a", 0)))
        val keycaps = "4\uFE0F\u20E38\u0332"
        val plain = Normalizer.plain(keycaps)
        assertEquals("48", plain.text)
        assertEquals(0 until 3, plain.source(0..0))
        assertEquals(keycaps, keycaps.substring(plain.source(0..1)))
        assertEquals(listOf("112"), Normalizer.words("1\uFE0F\u20E31\uFE0F\u20E32\uFE0F\u20E3"))
        assertEquals(listOf("112"), Normalizer.words("1\u03321\u03322\u0332"))
        assertTrue(listOf(0x20E3, 0x0332, 0x0301, 0x0903).all(Normalizer::isMark))
        // Re-check of the sixth safety fix, I1: every script's digit is its ASCII digit, and a full-width form its ASCII form.
        val digits = Normalizer.plain("\u0664\u0661 \uFF11\uFF12 \uD835\uDFD1 \uFF21\uFF22")
        assertEquals("41 12 3 AB", digits.text)
        assertEquals(6 until 8, digits.source(6..6))
    }

    @Test
    fun aDecimalDigitOfAnyScriptIsItsAsciiDigit() {
        val ones = listOf(0x31, 0x661, 0x6F1, 0x967, 0xFF11, 0x1D7CF)
        for (one in ones) assertEquals(Integer.toHexString(one), '1', Normalizer.asciiDigit(one))
        assertEquals('9', Normalizer.asciiDigit(0x669))
        assertEquals(null, Normalizer.asciiDigit('\u00B2'.code))
        assertEquals(null, Normalizer.asciiDigit('a'.code))
    }

    // Plan 8C's whole-plan review, I1: one line rule for a text's lines, the one that lineBreakAt gives: LF, CR, CR LF as
    // one, U+2028 and U+2029, so that no file's line starts a line of Kestrel's own unindented.
    @Test
    fun linesSplitAtEveryLineBreakAndReadCrLfAsOne() {
        assertEquals(listOf("a", "b", "c", "d", "e", ""), Normalizer.lines("a\r\nb\rc\u2028d\u2029e\n"))
        assertEquals(listOf("one line"), Normalizer.lines("one line"))
        assertEquals(listOf(""), Normalizer.lines(""))
    }
}
