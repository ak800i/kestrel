package dev.kestrel.conversation.store

import dev.kestrel.conversation.model.ConversationId

/**
 * The conversation whose command started the task that began at [startedAt], for the activity log's link: the one with a
 * command at most [START_MILLIS] before it, the closest when there are several, or null when it is no longer kept, since
 * [sinceWall]. It reads the body of a past conversation only when the task began during it.
 */
suspend fun ConversationStore.startedBy(startedAt: Long, sinceWall: Long): ConversationId? {
    val past = try {
        list()
    } catch (e: PastUnavailableException) {
        emptyList()
    }
    val during = past.filter { it.openedAtWall <= startedAt && it.lastWall >= maxOf(sinceWall, startedAt - START_MILLIS) }
    return (listOfNotNull(open()) + getAll(during.map { it.id }).values)
        .mapNotNull { conversation -> conversation.records.map { startedAt - it.atWall }.filter { it in 0..START_MILLIS }.minOrNull()?.let { conversation.id to it } }
        .minByOrNull { it.second }?.first
}

// From a command to its task's first entry in the log: Kestrel chooses the model and looks at the screen first.
private const val START_MILLIS = 60_000L
