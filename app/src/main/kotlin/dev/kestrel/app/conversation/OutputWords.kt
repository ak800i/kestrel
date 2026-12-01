package dev.kestrel.app.conversation

import dev.kestrel.app.conversation.markdown.MarkdownBlocks
import dev.kestrel.conversation.channel.ChannelOutput

/**
 * The words of an output as the voice speaks them and the bar shows them: the model's Markdown without its marks, a link by
 * its words (spec 22.2.5; plan 8B). Both channels take every output's words here, so that no path shows the marks.
 */
internal val ChannelOutput.words: String
    get() = MarkdownBlocks.plain(
        when (this) {
            is ChannelOutput.Said -> text
            is ChannelOutput.Shown -> text
            is ChannelOutput.Report -> text
        },
    )
