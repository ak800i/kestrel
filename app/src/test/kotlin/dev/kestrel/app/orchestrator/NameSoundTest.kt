package dev.kestrel.app.orchestrator

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NameSoundTest {
    @Test
    fun theNamesOwnSoundsCountHoweverTheyAreSpelt() {
        for (word in listOf("kestrel", "kestral", "castrel", "castrol", "kestrell", "cestrol", "gastral", "questrel", "kestrels")) {
            assertTrue(word, NameSound.isName(word, spotted = false))
        }
    }

    @Test
    fun aWordOneSoundAwayNeedsTheSpotterUnlessItIsWrittenWithAK() {
        for (word in listOf("castro", "gastro", "pastrel", "testrel", "hestrel", "queestrela", "casttrue")) {
            assertFalse(word, NameSound.isName(word, spotted = false))
            assertTrue(word, NameSound.isName(word, spotted = true))
        }
        assertTrue(NameSound.isName("kestra", spotted = false))
        assertTrue(NameSound.isName("kestrim", spotted = false))
    }

    // "Kettle" and "kernel" counted by their letters once the spotter had fired.
    @Test
    fun ordinaryWordsNearTheNameNeverCountByThemselves() {
        val words = listOf(
            "castle", "kettle", "kernel", "control", "central", "question", "crystal", "chestroll", "justroll", "coastal", "gastric", "nostril", "castor",
        )
        for (word in words) assertFalse(word, NameSound.isName(word, spotted = true))
    }

    @Test
    fun aLetterOfAnotherLanguageCountsAsItsPlainLetter() {
        assertEquals(NameSound.distance("kestrel"), NameSound.distance("késtrél"))
        assertEquals(NameSound.distance("kasstrel"), NameSound.distance("kaßtrel"))
    }

    @Test
    fun whatMayBeLearnedIsNearTheNameAndNoOrdinaryWord() {
        assertEquals(NameSound.Learnable.YES, NameSound.learnable(listOf("castro")))
        assertEquals(NameSound.Learnable.YES, NameSound.learnable(listOf("kestão")))
        assertEquals(NameSound.Learnable.YES, NameSound.learnable(listOf("cast", "true")))
        assertEquals(NameSound.Learnable.ORDINARY, NameSound.learnable(listOf("castle")))
        assertEquals(NameSound.Learnable.ORDINARY, NameSound.learnable(listOf("coastal")))
        // Two words must come nearer than one, because "guess the" and "cast a" are ordinary speech.
        assertEquals(NameSound.Learnable.OTHER, NameSound.learnable(listOf("guess", "the")))
        assertEquals(NameSound.Learnable.OTHER, NameSound.learnable(listOf("cast", "a")))
        assertEquals(NameSound.Learnable.OTHER, NameSound.learnable(listOf("control")))
        assertEquals(NameSound.Learnable.OTHER, NameSound.learnable(listOf("thank", "you")))
        assertEquals(NameSound.Learnable.OTHER, NameSound.learnable(emptyList()))
    }
}
