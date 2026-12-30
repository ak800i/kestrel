package dev.kestrel.app.orchestrator

import dev.kestrel.commands.text.Normalizer

/**
 * The words of a spoken answer as the answers' readers compare them (design D2 of sub-project 5; design spec, section
 * 22.7.2): Normalizer's words without the polite words and without the name, so that "Confirm." counts like "confirm",
 * "Kestrel, yes please" like "yes" and "Yes, Kestrel." like "yes". Whether the name started the utterance, which only an
 * acceptance of the offer needs, is the caller's to say.
 */
internal object AnswerWords {
    /** The one answer that lets Kestrel call an emergency number (`CallCommands.confirmed`). */
    val EMERGENCY_YES = listOf("yes", "call")

    private val FILLERS = setOf("please", "now", "ok", "okay", "thanks", "thank", "you", "oh", "well")

    /** The words of [text] that count for an answer; [named] says whether Kestrel heard the name, as [Requests.read] takes it. */
    fun phrase(text: String, named: Boolean): String =
        Normalizer.words(text).filter { it !in FILLERS && Requests.read(it, named) != Request.Name }.joinToString(" ")

    /** Whether [words], without the name, are one of the fixed answers to a question or an offer of Kestrel's. */
    fun isAnswer(words: List<String>): Boolean =
        words.filter { it !in FILLERS }.let { it == EMERGENCY_YES || it.joinToString(" ") in VoiceAnswers.FIXED || it.joinToString(" ") in OfferAnswers.FIXED }
}
