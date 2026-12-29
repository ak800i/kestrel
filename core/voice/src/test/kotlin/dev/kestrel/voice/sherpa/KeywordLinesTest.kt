package dev.kestrel.voice.sherpa

import dev.kestrel.voice.Keyword
import dev.kestrel.voice.KeywordTuning
import dev.kestrel.voice.SpokenName
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class KeywordLinesTest {
    private val lines = KeywordLines.text().lines().filter { it.isNotEmpty() }

    @Test
    fun everyLineNamesAKeywordAndEveryKeywordHasALine() {
        val named = lines.map { line -> KeywordLines.keyword(line.substringAfterLast(" @")) }

        assertEquals(Keyword.entries.toSet(), named.toSet())
    }

    @Test
    fun theTuningGoesOnEveryLine() {
        val tuned = KeywordLines.text(KeywordTuning(boost = 3.5f, threshold = 0.05f)).lines().filter { it.isNotEmpty() }

        assertEquals(lines.size, tuned.size)
        assertTrue(tuned.all { " :3.5 #0.05 @" in it })
        // Kestrel's values since plan 2A.
        assertTrue(lines.all { " :2.0 #0.15 @" in it })
    }

    @Test
    fun theOwnersSpellingsAddToKestrelsOwnAndOnlyTheNameTakesHisTuning() {
        val his = SpokenName(listOf("▁K IS S TE LL"), KeywordTuning(boost = 3f, threshold = 0.07f))
        val taught = KeywordLines.text(name = his).lines().filter { it.isNotEmpty() }
        val (name, others) = taught.partition { it.endsWith("@kestrel") }

        assertEquals(lines.size + 1, taught.size)
        assertTrue("▁K IS S TE LL :3.0 #0.07 @kestrel" in name)
        assertTrue(name.all { " :3.0 #0.07 @" in it })
        assertEquals(lines.filterNot { it.endsWith("@kestrel") }, others)
        assertEquals(KeywordLines.text(), KeywordLines.text(name = SpokenName(listOf("▁K EST RE L"))))
    }

    // One unknown piece ends the process while the spotter loads.
    @Test
    fun aSpellingWithAPieceThatTheModelDoesNotKnowIsLeftOut() {
        val pieces = setOf("▁K", "EST", "RE", "L", "▁")
        val name = SpokenName(listOf("▁K EST RE L", "▁K EST ZZ L", "▁K EST  L", "", "▁K EST\nL", "▁K :9 L"))

        assertEquals(listOf("▁K EST RE L"), KeywordLines.spellable(name, pieces).spellings)
    }

    @Test
    fun anUnknownNameIsNoKeyword() {
        assertEquals(null, KeywordLines.keyword(""))
    }
}
