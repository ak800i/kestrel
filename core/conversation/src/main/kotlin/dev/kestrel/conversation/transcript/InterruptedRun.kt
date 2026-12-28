package dev.kestrel.conversation.transcript

import dev.kestrel.agent.EndReason
import dev.kestrel.agent.transcript.TokenUsage
import dev.kestrel.agent.transcript.TurnEvent

/**
 * The end of a run that never got its own (plan 8B): the end of Kestrel's process cut it, so its loop never closed it.
 * Its end is [EndReason.INTERRUPTED] (stored as `interrupted`), and its totals are what its stored events know: its
 * requests, its steps (the distinct steps of its results), its working time as the sum of its replies' and actions' times,
 * the time from its first event to its last on the wall clock, the credits and tokens of its responses and calls, and the names of the
 * models that its requests went to, in the order of their first use. Only its summaries are read, never its details.
 */
internal object InterruptedRun {
    fun end(run: String, events: List<EventSummary>): TurnEvent.RunEnded {
        val requests = events.filter { it.kind == EventKind.REQUEST_SENT }.mapNotNull { it.summary }
        val responses = events.filter { it.kind == EventKind.RESPONSE_RECEIVED }.mapNotNull { it.summary }
        val results = events.filter { it.kind == EventKind.RESULT_SENT }.mapNotNull { it.summary }
        // A result has a cost only when its call cost something beside the responses.
        val paid = responses + results
        return TurnEvent.RunEnded(
            run,
            EndReason.INTERRUPTED,
            handedToAgent = false,
            requests = requests.size,
            steps = results.mapNotNull { it.step }.distinct().size,
            workMillis = responses.sumOf { it.millis ?: 0L } + results.sumOf { it.millis ?: 0L },
            elapsedMillis = if (events.isEmpty()) 0L else events.maxOf { it.atWall } - events.minOf { it.atWall },
            credits = paid.sumOf { it.credits ?: 0.0 },
            usage = paid.fold(TokenUsage.NONE) { sum, it ->
                sum + TokenUsage(it.inputTokens ?: 0L, it.outputTokens ?: 0L, it.cachedTokens ?: 0L, 0L, 0L, it.tokensEstimated)
            },
            models = requests.mapNotNull { it.modelName ?: it.model }.distinct(),
        )
    }
}
