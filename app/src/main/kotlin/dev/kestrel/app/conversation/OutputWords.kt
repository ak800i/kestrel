package dev.kestrel.app.conversation

import dev.kestrel.app.conversation.markdown.MarkdownBlocks
import dev.kestrel.conversation.channel.ChannelOutput
import dev.kestrel.conversation.channel.ChannelQuestion
import dev.kestrel.conversation.channel.QuestionKind

/**
 * The words of an output as the voice speaks them and the bar shows them: the model's Markdown without its marks, a link by
 * its words (spec 22.2.5; plan 8B). Both channels take every output's words here, so that no path shows the marks.
 */
internal val ChannelOutput.words: String
    get() = plain(
        when (this) {
            is ChannelOutput.Said -> text
            is ChannelOutput.Shown -> text
            is ChannelOutput.Report -> text
        },
    )

/**
 * A question by the same rule as an output's [words] (spec 22.2.5; plan 8B): its card's text, its choices and its spoken
 * form without the model's Markdown marks, so that no card and no speech shows or says them. Both channels ask every
 * question in this form. A memory question ([QuestionKind.MEMORY], and its last round [QuestionKind.MEMORY_FINAL], which
 * a route suggestion's spoken question shares) is the exception: it is shown and spoken literally,
 * because the owner's yes authorizes exactly the entry or line that Kestrel writes (D44; plan 8E), so a link's target, emphasis,
 * backticks and escapes stay.
 */
internal val ChannelQuestion.words: ChannelQuestion
    get() = if (kind == QuestionKind.MEMORY || kind == QuestionKind.MEMORY_FINAL) this else copy(text = plain(text), spoken = plain(spoken), choices = choices.map(::plain))

// The one rule of the channels' words.
private fun plain(text: String): String = MarkdownBlocks.plain(text)
