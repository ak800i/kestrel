package dev.kestrel.agent

import org.junit.Assert.assertEquals
import org.junit.Test

class EarTextTest {
    @Test
    fun aLinkANumberOfTheScreenAndAStepAreNotReadOut() {
        assertEquals("I saved a link in Notes.", EarText.of("I saved https://example.com/a?b=1&c=2 in Notes."))
        assertEquals("It's at a link.", EarText.of("It's at www.example.com/menu."))
        assertEquals("I tapped Save.", EarText.of("I tapped Save [12] (step 4)."))
    }

    @Test
    fun linesBecomeOneSentenceWithPauses() {
        assertEquals("Two notes: milk, eggs", EarText.of("Two notes:\n\nmilk\neggs"))
        assertEquals("Done. All of it!", EarText.of("Done...  All of it!!"))
    }

    @Test
    fun ordinaryWordsStayAsTheyAre() {
        val text = "Your flight leaves at 14:35 from gate B12; it's 2.5 hours long."

        assertEquals(text, EarText.of(text))
    }

    @Test
    fun aLongQuoteIsTheTextAndAShortOneStays() {
        assertEquals("Typing the text to Ana", EarText.withoutLongQuotes("Typing \"I'm going to be ten minutes late\" to Ana"))
        assertEquals("Typing the text to Ana", EarText.withoutLongQuotes("Typing 'I'm going to be late' to Ana"))
        assertEquals("Opening the list “Weekend shopping”", EarText.withoutLongQuotes("Opening the list “Weekend shopping”"))
        assertEquals("Opening Ana's chat", EarText.withoutLongQuotes("Opening Ana's chat"))
    }

    // A reason is cut at its limit, which can leave a quote open.
    @Test
    fun aQuoteThatWasCutBeforeItsEndIsTheTextToo() {
        assertEquals("Typing the text", EarText.withoutLongQuotes("Typing \"I'm going to be ten minutes la"))
    }
}
