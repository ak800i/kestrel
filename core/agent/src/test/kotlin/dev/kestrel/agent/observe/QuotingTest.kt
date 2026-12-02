package dev.kestrel.agent.observe

import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import org.junit.Assert.assertEquals
import org.junit.Test

/** Design D13 of sub-project 6: datamarking's quoting of untrusted text, and today's quoting with marking off. */
class QuotingTest {
    private val on = Quoting(marked = true)

    @Test
    fun withMarkingOffUntrustedTextIsQuotedAsBeforeWithoutItsHiddenCharacters() {
        assertEquals(ScreenText.quote("Say \"hi\"\tto Ana", 80), Quoting.OFF.untrusted("Say \"hi\"\tto Ana", 80) { it })
        assertEquals(ScreenText.quoteWhole("sent \"it\" to Ana"), Quoting.OFF.quoteWhole("sent \"it\" to Ana"))
        assertEquals("\"ab c\"", Quoting.OFF.quote("a\u02C6b c", 80))
        // The hidden characters go before the cut, so that they take no place in it.
        assertEquals("\"abc…\"", Quoting.OFF.quote("a\u200Bb\u2066cd", 3))
        assertEquals("Kestrel fixtures", Quoting.OFF.bare("Kestrel fixtures", 80))
        assertEquals("a\u02C6b", Quoting.OFF.unmarked("a\u02C6b"))
    }

    @Test
    fun everyRunOfWhitespaceBecomesOneMarkAfterTheEscaping() {
        assertEquals("\"Send\u02C6to\u02C6Ana\"", on.quote("Send to  Ana", 80))
        // A tab is a space after the escaping, and a line break the two characters \n, which are no whitespace.
        assertEquals("\"a\u02C6b\\nc\"", on.quote("a\tb\nc", 80))
        // No-break, narrow no-break, figure and ideographic spaces are spaces too.
        assertEquals("\"a\u02C6b\u02C6c\u02C6d\u02C6e\"", on.quote("a\u00A0b\u202Fc\u2007d\u3000e", 80))
        // Blanks that show as spaces but are letters or symbols to Unicode separate words too, and marking off keeps them.
        assertEquals("\"a\u02C6b\u02C6c\u02C6d\u02C6e\u02C6f\"", on.quote("a\u2800b\u3164c\u115Fd\u1160e\uFFA0 f", 80))
        assertEquals("\"a\u2800b\"", Quoting.OFF.quote("a\u2800b", 80))
        assertEquals("\"Say\u02C6\\\"hi\\\"\"", on.quote("Say \"hi\"", 80))
        assertEquals("Kestrel\u02C6fixtures", on.bare("Kestrel fixtures", 80))
        // The cut comes before the marks, so a marked text is never longer than an unmarked one.
        assertEquals("\"a\u02C6b…\"", on.quote("a b c d", 3))
        assertEquals("\"" + "x\u02C6".repeat(99) + "x\"", on.quoteWhole("x ".repeat(99) + "x"))
    }

    @Test
    fun everyHiddenCharacterIsRemovedBeforeTheRedactorReadsTheTextInBothModes() {
        val hidden = listOf("\u02C6", "\u200B", "\u200C", "\u200D", "\u200E", "\u200F", "\u2060", "\uFEFF", "\u202A", "\u202E", "\u2066", "\u2069", "\u0007", "\u000B", "\u001F", "\u0085", "\uE000", "\uDB40\uDC41", "\uDB80\uDC00")
        for (mode in listOf(Quoting.OFF, on)) {
            for (character in hidden) {
                val read = mutableListOf<String>()

                val quoted = mode.untrusted("Send${character}to${character}Ana", 80) { read += it; it }

                assertEquals(character, listOf("SendtoAna"), read)
                assertEquals(character, "\"SendtoAna\"", quoted)
            }
        }
    }

    @Test
    fun aMarkInTheSourceIsRemovedBeforeTheRedactorReadsIt() {
        val read = mutableListOf<String>()

        val quoted = on.untrusted("Send\u02C6to\u02C6Ana now", 80) { read += it; it }

        assertEquals(listOf("SendtoAna now"), read)
        assertEquals("\"SendtoAna\u02C6now\"", quoted)
        assertEquals("\"SendtoAna now\"", Quoting.OFF.untrusted("Send\u02C6to\u02C6Ana now", 80) { it })
    }

    @Test
    fun aMarkedTextLeavesTheRequestWithASpaceForEachMark() {
        assertEquals("typed into \"Send to Ana\"", on.unmarked("typed into \"Send\u02C6to\u02C6Ana\""))
        assertEquals(Quoting.OFF.quote("Send to Ana", 80), on.unmarked(on.quote("Send to Ana", 80)))
    }

    @Test
    fun aRecordedLabelIsMarkedOnlyInsideItsQuotesAndTheModelsArgumentsLoseTheirMarks() {
        assertEquals("id \"Send\u02C6now\"", on.markQuoted("id \"Send now\""))
        // An escaped quote does not close the label, and a run of spaces is one mark.
        assertEquals("\"a\\\"\u02C6b\" (2)", on.markQuoted("\"a\\\"  b\" (2)"))
        assertEquals("id \"Send now\"", Quoting.OFF.markQuoted("id \"Send now\""))
        assertEquals("\"Send\u02C6now\" id \"x\u02C6y\"", on.markQuoted("\"Send\u2800now\" id \"x \u3164y\""))
        val arguments = buildJsonObject {
            put("text", "I'm\u02C6\u02C6late")
            putJsonArray("notes") { add(buildJsonObject { put("app", "Kestrel\u02C6fixtures") }) }
            put("target", 3)
        }

        assertEquals(
            buildJsonObject {
                put("text", "I'm  late")
                putJsonArray("notes") { add(buildJsonObject { put("app", "Kestrel fixtures") }) }
                put("target", 3)
            },
            on.unmarkedArguments(arguments),
        )
        assertEquals(arguments, Quoting.OFF.unmarkedArguments(arguments))
    }

    // A quoted text is read only once a text that goes to the model holds it as one whole unit, as the marks see it: a
    // quoted text as a whole quote, an app's label outside every quote, never inside the owner's quoted words. What is read
    // is the text as Kestrel quoted it, before the escaping, so that no escape joins two words (spec 16.5).
    @Test
    fun aCollectingQuotingKeepsEachQuotedTextUntilASentTextHoldsItAsAWholeUnit() {
        for (mode in listOf(Quoting.OFF, on)) {
            val quoted = QuotedTexts()
            val quoting = mode.collecting(quoted)
            val label = quoting.quote("Say \"hi\"\nto  Ana", 80)
            quoting.quote("left out", 80)
            val app = quoting.bare("Photos", 80)
            val recorded = quoting.markQuoted("id \"Open it\"")

            assertEquals(emptyList<String>(), quoted.sent("The owner said: \"show my Photos\"\nThe owner said: \"left\""))
            assertEquals(listOf("Say \"hi\"\nto  Ana", "Photos"), quoted.sent("The owner said: \"x\"\n[1] $label in $app"))
            assertEquals(listOf("Open it"), quoted.sent("Recorded: $recorded"))
            assertEquals(emptyList<String>(), quoted.sent("[1] $label"))
        }
    }

    // A line that Kestrel or the model wrote is quoted as data, as an untrusted text is, but only the untrusted texts that
    // Kestrel's own line quotes inside it are read, and nothing of the model's words (spec 16.5).
    @Test
    fun aWrittenLineIsQuotedAsDataButOnlyTheUntrustedTextsThatKestrelQuotesInItAreRead() {
        for (mode in listOf(Quoting.OFF, on)) {
            val quoted = QuotedTexts()
            val quoting = mode.collecting(quoted)
            val did = "turned on \"Wi-Fi \\\"5G\\\" hotspot\" and sent the message to Ana"
            val kestrel = quoting.quoteWritten(did, 200, WrittenBy.KESTREL)
            val model = quoting.quoteWritten("I will open \"Settings\" now", 200, WrittenBy.MODEL)
            val whole = quoting.quoteWritten(did, null, WrittenBy.KESTREL)

            assertEquals(mode.quote(did, 200), kestrel)
            assertEquals(mode.quoteWhole(did), whole)
            assertEquals(mode.quote("I will open \"Settings\" now", 200), model)
            assertEquals(listOf("Wi-Fi \"5G\" hotspot"), quoted.sent("Kestrel did: $kestrel\nKestrel said: $model"))
        }
    }
}
