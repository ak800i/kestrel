package dev.kestrel.voice.sherpa

import dev.kestrel.voice.Keyword
import dev.kestrel.voice.KeywordTuning
import dev.kestrel.voice.SpokenName
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class KeywordLinesTest {
    private val lines = lines()

    /** Every line that the spotter gets: those of its stream, and those of its file. */
    private fun lines(tuning: KeywordTuning = KeywordTuning(), vararg names: SpokenName = arrayOf(SpokenName())): List<String> =
        KeywordLines.names(names.toList(), EveryPiece, tuning).split('/') + KeywordLines.others(tuning).lines().filter { it.isNotEmpty() }

    private object EveryPiece : Set<String> by emptySet() {
        override fun contains(element: String) = true
    }

    @Test
    fun everyLineNamesAKeywordAndEveryKeywordHasALine() {
        val named = lines.map { line -> KeywordLines.keyword(line.substringAfterLast(" @")) }

        assertEquals(Keyword.entries.toSet(), named.toSet())
    }

    @Test
    fun theTuningGoesOnEveryLine() {
        val tuned = lines(KeywordTuning(boost = 3.5f, threshold = 0.05f))

        assertEquals(lines.size, tuned.size)
        assertTrue(tuned.all { " :3.5 #0.05 @" in it })
        // Kestrel's values since plan 2A.
        assertTrue(lines.all { " :2.0 #0.15 @" in it })
    }

    @Test
    fun theOwnersSpellingsAddToKestrelsOwnAndOnlyTheNameTakesHisTuning() {
        val his = SpokenName(listOf("▁K IS S TE LL"), KeywordTuning(boost = 3f, threshold = 0.07f))
        val taught = lines(names = arrayOf(his))
        val (name, others) = taught.partition { it.endsWith("@kestrel") }

        assertEquals(lines.size + 1, taught.size)
        assertTrue("▁K IS S TE LL :3.0 #0.07 @kestrel" in name)
        assertTrue(name.all { " :3.0 #0.07 @" in it })
        assertEquals(lines.filterNot { it.endsWith("@kestrel") }, others)
        assertEquals(lines, lines(names = arrayOf(SpokenName(listOf("▁K EST RE L")))))
    }

    // One unknown piece ends the process while the spotter loads.
    @Test
    fun aSpellingWithAPieceThatTheModelDoesNotKnowIsLeftOut() {
        val pieces = setOf("▁K", "EST", "RE", "L", "▁")
        val name = SpokenName(listOf("▁K EST L", "▁K EST ZZ L", "▁K EST  L", "", "▁K EST\nL", "▁K :9 L"))

        assertEquals("▁K EST RE L :2.0 #0.15 @kestrel/▁K EST L :2.0 #0.15 @kestrel", KeywordLines.names(listOf(name), pieces))
    }

    @Test
    fun theOwnersOtherNameCountsBesideKestrelWithATuningOfItsOwn() {
        val other = SpokenName(listOf("▁T O V AR"), KeywordTuning(3f, 0.07f), own = "tovari")
        val both = lines(names = arrayOf(SpokenName(), other))

        assertEquals(lines, both.filter { it in lines })
        val added = both - lines.toSet()
        assertTrue("▁T O V AR :3.0 #0.07 @kestrel" in added)
        // How a reader would split it; every piece counts here.
        assertTrue("▁TOVARI :3.0 #0.07 @kestrel" in added)
        assertTrue(added.all { it.endsWith(" :3.0 #0.07 @kestrel") })
    }

    @Test
    fun aNameIsWrittenInTheFewestPiecesThatTheModelKnows() {
        val pieces = setOf("▁", "▁T", "▁TO", "T", "O", "V", "A", "R", "I", "VA", "RI")

        assertEquals(listOf("▁TO VA RI", "▁TO VA R I", "▁TO V A RI", "▁T O VA RI"), KeywordLines.splits("tovari", pieces).take(4))
        assertEquals(KeywordLines.MOST_SPLITS, KeywordLines.splits("abababababab", setOf("▁A", "▁AB", "A", "B", "AB", "BA", "ABA")).size)
        // The model has no piece that starts a word with some letters, such as Z, and writes the marker of the start alone.
        assertEquals("▁ T O VA RI", KeywordLines.splits("tovari", pieces - setOf("▁T", "▁TO")).first())
        assertEquals("No piece holds a Q", emptyList<String>(), KeywordLines.splits("tovariq", pieces))
    }

    // A name that Kestrel suggests comes with the spellings that the measurement found for it.
    @Test
    fun aSuggestedNameHasItsMeasuredSpellings() {
        assertTrue(KeywordLines.SUGGESTED.size in 3..5)
        for (name in KeywordLines.SUGGESTED) {
            val measured = lines(names = arrayOf(SpokenName(own = name)))
            assertTrue(name, measured.count { it.endsWith("@kestrel") } > 3)
            assertTrue(name, measured.none { "▁${name.uppercase()} " in it })
        }
    }

    @Test
    fun anUnknownNameIsNoKeyword() {
        assertEquals(null, KeywordLines.keyword(""))
    }
}
