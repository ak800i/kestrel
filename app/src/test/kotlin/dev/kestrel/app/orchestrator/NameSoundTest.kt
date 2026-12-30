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
        assertEquals(NameSound.KESTREL.distance("kestrel"), NameSound.KESTREL.distance("késtrél"))
        assertEquals(NameSound.KESTREL.distance("kasstrel"), NameSound.KESTREL.distance("kaßtrel"))
    }

    @Test
    fun whatMayBeLearnedIsNearTheNameAndNoOrdinaryWord() {
        assertEquals(NameSound.Learnable.YES, NameSound.KESTREL.learnable(listOf("castro")))
        assertEquals(NameSound.Learnable.YES, NameSound.KESTREL.learnable(listOf("kestão")))
        assertEquals(NameSound.Learnable.YES, NameSound.KESTREL.learnable(listOf("cast", "true")))
        assertEquals(NameSound.Learnable.ORDINARY, NameSound.KESTREL.learnable(listOf("castle")))
        assertEquals(NameSound.Learnable.ORDINARY, NameSound.KESTREL.learnable(listOf("coastal")))
        // Two words must come nearer than one, because "guess the" and "cast a" are ordinary speech.
        assertEquals(NameSound.Learnable.OTHER, NameSound.KESTREL.learnable(listOf("guess", "the")))
        assertEquals(NameSound.Learnable.OTHER, NameSound.KESTREL.learnable(listOf("cast", "a")))
        assertEquals(NameSound.Learnable.OTHER, NameSound.KESTREL.learnable(listOf("control")))
        assertEquals(NameSound.Learnable.OTHER, NameSound.KESTREL.learnable(listOf("thank", "you")))
        assertEquals(NameSound.Learnable.OTHER, NameSound.KESTREL.learnable(emptyList()))
    }

    // Section 8.3: the owner's own name learns as "Kestrel" does, with every ordinary word kept out.
    @Test
    fun anotherNameLearnsByTheSameRule() {
        val montana = NameSound("montana", setOf("month", "and", "mundane"))

        assertEquals(0, montana.distance("mantanna"))
        assertEquals(NameSound.Learnable.YES, montana.learnable(listOf("lantana")))
        assertEquals(NameSound.Learnable.YES, montana.learnable(listOf("mon", "tana")))
        assertEquals(NameSound.Learnable.ORDINARY, montana.learnable(listOf("mundane")))
        assertEquals(NameSound.Learnable.OTHER, montana.learnable(listOf("month", "and")))
        assertEquals(NameSound.Learnable.OTHER, montana.learnable(listOf("castro")))
    }
}
