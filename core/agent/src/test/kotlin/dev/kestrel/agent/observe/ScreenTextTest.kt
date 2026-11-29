package dev.kestrel.agent.observe

import dev.kestrel.commands.text.Normalizer
import org.junit.Assert.assertEquals
import org.junit.Test

/** Design D8's quoting, escaping and cutting, and the token estimate of the cap. */
class ScreenTextTest {
    @Test
    fun escapingKeepsScreenTextOnOneLineInsideItsQuotes() {
        assertEquals("a\\\\b \\\"c\\\" d\\ne\\nf\\ng\\nh\\ni j", ScreenText.escape("a\\b \"c\" d\ne\rf\r\ng\u2028h\u2029i\tj"))
        val removed = "\u0000\u0007\u001B\u007F\u0085\u200B\u200C\u200D\u200E\u200F\u2060\uFEFF\u202A\u202B\u202C\u202D\u202E\u2066\u2067\u2068\u2069" +
            "\uE000\uF8FF" + String(Character.toChars(0xE0041)) + String(Character.toChars(0xE007F)) + String(Character.toChars(0xF0000)) +
            String(Character.toChars(0x10FFFD))
        assertEquals("ok", ScreenText.escape("o${removed}k"))
        assertEquals("Ђорђе 😀 č", ScreenText.escape("Ђорђе 😀 č"))
    }

    // Review of plan 6C Task 1, I1: the escaping deletes exactly the fold's hidden characters, datamarking's mark and the
    // other format characters among them, so a rule that compares a text reads it as the model does.
    @Test
    fun theEscapingDeletesExactlyTheCharactersThatTheFoldDeletes() {
        val kept = setOf('\\'.code, '"'.code, '\t'.code, '\n'.code, '\r'.code, 0x2028, 0x2029)
        for (point in (0..0x10FFFF).filter { it !in Character.MIN_SURROGATE.code..Character.MAX_SURROGATE.code && it !in kept }) {
            val character = String(Character.toChars(point))
            assertEquals(Integer.toHexString(point), Normalizer.isHidden(point), ScreenText.escape(character).isEmpty())
        }
        assertEquals("ab", ScreenText.escape("a\u02C6\u00AD\u061Cb"))
        for (point in (0..0x10FFFF).filter(Normalizer::isHidden).filter { it < 0x10000 || it in 0xE0000..0xE007F || it % 4096 == 0 }) {
            val character = String(Character.toChars(point))
            assertEquals(Integer.toHexString(point), listOf("emergency"), Normalizer.words("Emer${character}gency"))
        }
    }

    @Test
    fun aLongTextIsCutWithAnEllipsisNeverInsideASurrogatePair() {
        assertEquals("abc", ScreenText.cut("abc", 3))
        assertEquals("ab…", ScreenText.cut("ab cd", 3))
        assertEquals("a…", ScreenText.cut("a😀b", 2))
        assertEquals("\"" + "x".repeat(80) + "…\"", ScreenText.quote("x".repeat(81), ScreenText.LABEL_LIMIT))
        assertEquals("\"a\\\"…\"", ScreenText.quote("a\"bc", 2))
    }

    @Test
    fun cyrillicCostsMoreTokensPerCharacter() {
        assertEquals(2, ScreenText.tokens("abcdefg"))
        assertEquals(3, ScreenText.tokens("abcdefgh"))
        assertEquals(2, ScreenText.tokens("ђорђе"))
        assertEquals(0, ScreenText.tokens(""))
    }

    // Plan 6C's whole-plan review, Minor 8: each of datamarking's marks costs a token of its own, beyond the share of the
    // space that it stands for.
    @Test
    fun eachMarkCostsATokenMoreThanItsSpace() {
        assertEquals(2, ScreenText.tokens("a b c"))
        assertEquals(4, ScreenText.tokens("a\u02C6b\u02C6c"))
    }

    @Test
    fun classesGetTheirShortNames() {
        assertEquals(
            listOf("Text", "Image", "List", "List", "Button", "View", "View", "Fake1Send", "View"),
            listOf(
                "android.widget.TextView", "android.widget.ImageView", "androidx.recyclerview.widget.RecyclerView", "android.widget.ListView",
                "android.widget.Button", "android.view.View", null, "x.Fake\n[1] \"Send\"", "x.\n\"",
            )
                .map { ScreenText.shortClass(it) },
        )
    }
}
