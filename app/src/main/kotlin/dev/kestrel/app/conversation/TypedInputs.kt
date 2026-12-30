package dev.kestrel.app.conversation

import dev.kestrel.app.listen.CalledNames
import dev.kestrel.app.orchestrator.Request
import dev.kestrel.app.orchestrator.Requests
import dev.kestrel.app.orchestrator.VoiceAnswers
import dev.kestrel.conversation.channel.QuestionKind
import dev.kestrel.conversation.engine.ConversationView
import dev.kestrel.conversation.goal.SkillStart
import dev.kestrel.conversation.model.ChannelAnswer
import dev.kestrel.conversation.model.InputIntent

/**
 * The owner's typed words on Kestrel's own screen as an input of the conversation (design 12.2 of sub-project 7), read by
 * plan 7D's typed reading (`Requests.typed`): only the exact name, or the owner's own name for Kestrel (spec 8.3), counts, Kestrel's own requests need no name, and the
 * requests that only the voice reads, such as "never mind", "turn off" and "forget it", stay the owner's words. "Stop" and
 * "cancel" always stop. While [view]'s question waits, the words answer it as the voice reads spoken words
 * (`VoiceAnswers`), a memory question's other words being the owner's edited entry (plan 8E), and the answer names that question's number, so that it never answers a later one (plan 7D's
 * `InputIntent.Answer(answer, question)`); the input's arrival on the text channel tells the conversation that the owner
 * answered on Kestrel's own screen, so the goal looks afresh (design 10.3; plan 7B's `AnswerQuestion`). A confirmation is
 * the exception, because only its card's buttons answer it (design 10.3), so the words reach it as a command, which counts
 * as "no". A text that starts a skill with its `/` (spec 22.6.3; plan 8F) is a command whole, as typed: its `/` is no word
 * that the typed reading would drop, and its words are the skill's task, never Kestrel's own requests. Null for a text
 * without words.
 */
internal object TypedInputs {
    // The questions that take the owner's own words.
    private val OWN_WORDS = setOf(QuestionKind.FREE, QuestionKind.MEMORY)

    fun read(typed: String, view: ConversationView, names: CalledNames = CalledNames()): InputIntent? {
        val skill = SkillStart.parse(typed) != null
        val asking = view.asking
        val text = if (skill) typed else names.typed(typed, if (asking in OWN_WORDS) Requests.Words.FREE_ANSWER else Requests.Words.TYPED)
        val intent = (if (skill) InputIntent.Command(text.trim()) else Requests.typed(text)) ?: return null
        if (intent == InputIntent.Stop) return intent
        if (asking != null && asking != QuestionKind.CONFIRM) {
            // The words after the exact name, as the owner typed them.
            val words = (intent as? InputIntent.Command)?.text ?: text.trim()
            val answer = VoiceAnswers.read(asking, words, named = false, request = Request.Other(words))
                // A memory question's other words are the owner's entry as he wants it, the card's "Edit…" (plan 8E).
                ?: ChannelAnswer.Text(words).takeIf { asking == QuestionKind.MEMORY }
            answer?.let { return InputIntent.Answer(it, view.question) }
        }
        return intent
    }
}
