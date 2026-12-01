package dev.kestrel.app.conversation.screen

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** An expanded block's chunks (spec 22.2.4; plan 8B): at most 40 lines and 4,000 characters each. */
class ChunksTest {
    @Test
    fun aBlockIsCutIntoChunksOfAtMost40LinesThatKeepEveryLine() {
        val text = (1..100).joinToString("\n") { "Line $it" }

        val chunks = Chunks.of(text)

        assertEquals(listOf(40, 40, 20), chunks.map { it.lines().size })
        assertEquals(text, chunks.joinToString("\n"))
    }

    @Test
    fun aLongLineIsCutAt4000CharactersButNeverInsideASurrogatePair() {
        val line = "a".repeat(Chunks.CHARS - 1) + "\uD83D\uDE00" + "b".repeat(10)

        val chunks = Chunks.of(line)

        assertTrue(chunks.all { it.length <= Chunks.CHARS })
        assertEquals(line, chunks.joinToString(""))
        assertFalse(Character.isHighSurrogate(chunks.first().last()))
    }

    // Spec 22.2.4: a fully expanded block of 256 KB is laid out a chunk at a time, never as one huge text.
    @Test
    fun aBlockThatFillsItsEventsBoundIsManySmallChunks() {
        val text = (1..4_400).joinToString("\n") { "Line %05d - the quick brown fox jumps over the lazy dog".format(it) }

        val chunks = Chunks.of(text)

        assertEquals(110, chunks.size)
        assertTrue(chunks.all { it.lines().size <= Chunks.LINES && it.length <= Chunks.CHARS })
    }
}
