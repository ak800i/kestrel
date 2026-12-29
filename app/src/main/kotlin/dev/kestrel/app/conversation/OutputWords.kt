package dev.kestrel.app.conversation

import dev.kestrel.agent.EarText
import dev.kestrel.app.conversation.markdown.MarkdownBlocks
import dev.kestrel.conversation.ConversationTexts
import dev.kestrel.conversation.channel.AnswerWay
import dev.kestrel.conversation.channel.ChannelOutput
import dev.kestrel.conversation.channel.ChannelQuestion
import dev.kestrel.conversation.channel.QuestionEnding
import dev.kestrel.conversation.channel.QuestionKind

/**
 * The words of an output as the voice speaks them and the bar shows them: the model's Markdown without its marks, a link by
 * its words (spec 22.2.5; plan 8B), and without the numbers of elements and steps, which only Kestrel knows. Both channels take
 * every output's words here, so that no path shows the marks. The spoken copy of a question whose yes authorizes exact words is
 * as literal as the question itself ([ChannelQuestion.words]).
 */
internal val ChannelOutput.words: String
    get() = when (this) {
        is ChannelOutput.Said -> if (questionKind in EXACT_KINDS) text else plain(EarText.withoutReferences(text))
        is ChannelOutput.Shown -> plain(EarText.withoutReferences(text))
        is ChannelOutput.Report -> plain(EarText.withoutReferences(text))
        is ChannelOutput.EndedWhileLocked -> ConversationTexts.whileLocked(outcome)
    }

/**
 * The output as Kestrel says it aloud (spec 8.4): its [words] in [EarText]'s form, for [way] the ways of answering a question's
 * spoken copy ([aloud]).
 */
internal fun ChannelOutput.aloud(way: AnswerWay): String {
    val kind = (this as? ChannelOutput.Said)?.questionKind
    return if (kind != null) kind.aloud(words, way) else EarText.of(words)
}

/**
 * A question by the same rule as an output's [words] (spec 22.2.5; plan 8B): its card's text, its choices and its spoken
 * form without the model's Markdown marks, so that no card and no speech shows or says them. Both channels ask every
 * question in this form. The questions whose yes authorizes exact words are the exception, shown and spoken literally, so that a
 * link's target, emphasis, backticks and escapes stay: a confirmation, whose words are the text that goes out (spec 12.4), and a
 * memory question ([QuestionKind.MEMORY], and its last round [QuestionKind.MEMORY_FINAL], which a route suggestion's spoken
 * question shares), whose words are the entry or line that Kestrel writes (D44; plan 8E).
 */
internal val ChannelQuestion.words: ChannelQuestion
    get() = if (kind in EXACT_KINDS) this else copy(text = plain(text), spoken = plain(spoken), choices = choices.map(::plain))

/**
 * How Kestrel says a question of this kind aloud (spec 12.4): [spoken] with the ending that fits [way], the ways of
 * answering that work now. A question whose yes authorizes exact words, a confirmation or a memory question, keeps every
 * word; any other passes [EarText].
 */
internal fun QuestionKind.aloud(spoken: String, way: AnswerWay): String =
    QuestionEnding.ended(if (this in EXACT_KINDS) spoken else EarText.of(spoken), this, way)

private val EXACT_KINDS = setOf(QuestionKind.CONFIRM, QuestionKind.MEMORY, QuestionKind.MEMORY_FINAL)

// The one rule of the channels' words.
private fun plain(text: String): String = MarkdownBlocks.plain(text)
