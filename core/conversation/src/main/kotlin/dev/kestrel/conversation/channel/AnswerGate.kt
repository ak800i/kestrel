package dev.kestrel.conversation.channel

import dev.kestrel.conversation.model.AnswerSource
import dev.kestrel.conversation.model.ChannelAnswer

/**
 * The one rule of who may answer a question (spec 12.4), read when an answer is accepted, never when the question is asked:
 * a [guarded] question takes a spoken answer only when it is [AnswerSource.CLEARED], because a video's "yes" must approve
 * nothing, and only a card's button approves for good. The end of a wait and a withdrawal approve nothing, so they always
 * count.
 */
object AnswerGate {
    fun accepts(kind: QuestionKind, answer: ChannelAnswer, source: AnswerSource): Boolean = when (answer) {
        ChannelAnswer.Silence, ChannelAnswer.Interrupted -> true
        ChannelAnswer.Always -> source == AnswerSource.CARD
        else -> !guarded(kind) || source != AnswerSource.SPOKEN
    }

    /** Whether a yes to a question of [kind] sends, deletes, shares or acts in the owner's name. */
    fun guarded(kind: QuestionKind): Boolean = kind == QuestionKind.CONFIRM || kind == QuestionKind.SCREENSHOT || kind == QuestionKind.DELETE_HISTORY
}
