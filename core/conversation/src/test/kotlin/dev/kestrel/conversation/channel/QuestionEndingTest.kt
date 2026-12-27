package dev.kestrel.conversation.channel

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

class QuestionEndingTest {
    @Test
    fun aListeningKestrelAsksForTheWords() {
        assertEquals("Send it? Say confirm or cancel.", QuestionEnding.ended("Send it?", QuestionKind.CONFIRM, AnswerWay.VOICE))
        assertEquals("Delete it? Say yes or no.", QuestionEnding.ended("Delete it?", QuestionKind.DELETE_HISTORY, AnswerWay.VOICE))
        assertNull(QuestionEnding.of(QuestionKind.FREE, AnswerWay.VOICE))
    }

    @Test
    fun noQuestionAsksForWordsThatNothingHears() {
        for (kind in QuestionKind.entries) {
            for (way in listOf(AnswerWay.CARD, AnswerWay.CARD_OR_SPEAK)) {
                assertFalse("$kind $way", QuestionEnding.of(kind, way).orEmpty().startsWith("Say"))
            }
        }
        assertEquals("Tap Confirm or Cancel, or tap Speak to answer aloud.", QuestionEnding.of(QuestionKind.CONFIRM, AnswerWay.CARD_OR_SPEAK))
        assertEquals("Tap Speak to answer aloud.", QuestionEnding.of(QuestionKind.FREE, AnswerWay.CARD_OR_SPEAK))
        assertEquals("Tap Confirm or Cancel.", QuestionEnding.of(QuestionKind.CONFIRM, AnswerWay.CARD))
    }
}
