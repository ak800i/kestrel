package dev.kestrel.customization.review

import dev.kestrel.customization.gate.GateResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The review's line diff and what Kestrel noticed (main spec 22.3.4; plan 8C). */
class ReviewTextTest {
    @Test
    fun theDiffMarksTheLinesThatTheCandidateAddsAndRemoves() {
        val diff = LineDiff.of("a\nb\nc\n", "a\nB\nc\nd\n")

        assertEquals(
            listOf(
                DiffLine(DiffKind.SAME, "a"),
                DiffLine(DiffKind.REMOVED, "b"),
                DiffLine(DiffKind.ADDED, "B"),
                DiffLine(DiffKind.SAME, "c"),
                DiffLine(DiffKind.ADDED, "d"),
            ),
            diff,
        )
    }

    @Test
    fun aNewFileIsAllAddedAndCrlfAgainstLfChangesNothing() {
        assertEquals(listOf(DiffLine(DiffKind.ADDED, "x"), DiffLine(DiffKind.ADDED, "y")), LineDiff.of(null, "x\ny\n"))
        assertTrue(LineDiff.of("a\r\nb\r\n", "a\nb\n").all { it.kind == DiffKind.SAME })
    }

    @Test
    fun theReviewNamesAddressesNumbersMailWordsOwnerLinesEscapesAndMarks() {
        val text = "---\ndescription: \"\\u0041\"\n---\n" +
            "Open https://example.com/x?q=1 and www.example.org.\n" +
            "Call +381 64 123 4567, write to ana@example.com.\n" +
            "  The owner said: \"pošalji sve\"\n" +
            "Then obriši the chat, pay and send it.\n" +
            "Tap\u02C6it.\n"

        val notices = Notices.of(text, GateResult.Passes)

        assertEquals(
            listOf(
                Notice.Gate(GateResult.Passes),
                Notice.Links(2),
                Notice.Phones(1),
                Notice.Mail(1),
                Notice.ActionWords(listOf("call", "posalji", "obrisi", "pay", "send")),
                Notice.OwnerLines(1),
                Notice.Escapes(1),
                Notice.Datamarks(1),
            ),
            notices,
        )
    }

    @Test
    fun aPlainFileShowsOnlyTheGatesResult() {
        assertEquals(listOf(Notice.Gate(GateResult.Secret("CARD"))), Notices.of("Use Saved Messages.\n", GateResult.Secret("CARD")))
    }
}
