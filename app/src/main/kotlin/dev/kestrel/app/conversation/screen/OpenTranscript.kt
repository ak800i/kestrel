package dev.kestrel.app.conversation.screen

import dev.kestrel.conversation.model.ConversationId
import dev.kestrel.conversation.transcript.TranscriptStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel

/**
 * One conversation's transcript as a screen reads it (spec 22.2.4; plan 8B): its window of pages, which starts reading as
 * it is made, and its cache of details, in a scope of their own under [parent]'s, which [close] ends, and its parsed
 * Markdown, which every build of its items shares. Their failures go to [report] by their class.
 */
internal class OpenTranscript(val id: ConversationId, store: TranscriptStore, parent: CoroutineScope, report: (String, Throwable) -> Unit) {
    private val scope = CoroutineScope(parent.coroutineContext + SupervisorJob(parent.coroutineContext[Job]))

    val pager = TranscriptPager(transcriptReads(store, id), scope, report)

    val cache = DetailsCache({ seq -> store.details(id, seq) }, scope, report)

    val markdown = MarkdownTexts()

    fun close() = scope.cancel()

    override fun toString(): String = "OpenTranscript($pager, $cache, $markdown)"
}
