package dev.kestrel.privacy.logs

import kotlinx.serialization.Serializable

/**
 * What kind of activity-log entry this is (design spec, section 13.5). The agent writes a model call's new part of the
 * request ([PROMPT]), its reply with the usage and the cost ([REPLY]) and each safety decision ([SAFETY]) beside its
 * actions, notes and errors (design D25 and D32 item 46 of sub-project 5).
 */
@Serializable
enum class ActivityKind { ACTION, NOTE, ERROR, PROMPT, REPLY, SAFETY }

@Serializable
data class ActivityEvent(
    val kind: ActivityKind,
    val text: String,
    val taskId: String? = null,
)

/**
 * How a request in the network log ended (design spec, section 13.5). A request's entry is [RUNNING] while it runs, and
 * [UNFINISHED] when Kestrel's process ended before the request did (design D14 of sub-project 6).
 */
@Serializable
enum class NetworkOutcome { COMPLETED, FAILED, BLOCKED, RUNNING, UNFINISHED }

/**
 * One request in the network log. It never contains the query string, headers or bodies. [requestBytes],
 * [responseBytes] and [durationMillis] are measured when the request ends, so they are null while it runs and for a
 * request that Kestrel's process cut off. The sizes have no default, so that the stored entry and the export always say
 * them, as null when they are unknown; entries written before [durationMillis] existed read it as null. [web] marks a
 * search or a page request of a task (design spec, D55); an entry without it is none.
 */
@Serializable
data class NetworkEvent(
    val method: String,
    val host: String,
    val path: String,
    val requestBytes: Long?,
    val responseBytes: Long?,
    val status: Int? = null,
    val outcome: NetworkOutcome,
    val taskId: String? = null,
    val detail: String? = null,
    val durationMillis: Long? = null,
    val web: Boolean = false,
)
