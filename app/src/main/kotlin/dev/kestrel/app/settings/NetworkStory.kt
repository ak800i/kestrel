package dev.kestrel.app.settings

import dev.kestrel.agent.loop.TaskLogLine
import dev.kestrel.agent.loop.TaskLogLines
import dev.kestrel.privacy.logs.ActivityEvent
import dev.kestrel.privacy.logs.ActivityKind
import dev.kestrel.privacy.logs.LogEntry
import dev.kestrel.privacy.logs.NetworkEvent
import dev.kestrel.privacy.logs.NetworkOutcome
import dev.kestrel.privacy.network.ModelDownloadTag
import dev.kestrel.privacy.network.UpdateHosts

/** What Kestrel contacted a server for, as the network log's page names it. */
internal enum class ContactPurpose(val words: String) {
    PROVIDER("Your AI provider"),
    SEARCH("Web search through your AI provider"),
    PAGE("Web pages"),
    MODELS("Your AI provider's list of models"),
    UPDATE_CHECK("Update check"),
    UPDATE_DOWNLOAD("Download of an update"),
    SPEECH_MODELS("Download of the speech models"),
    NOT_ALLOWED("An address that Kestrel may not contact"),
    ;

    companion object {
        /** The gateway lets a request pass only for the web, an update, the speech models or a profile's provider (spec 13.1). */
        fun of(event: NetworkEvent): ContactPurpose = when {
            event.path == UpdateHosts.CHECK_LOG_PATH -> UPDATE_CHECK
            event.path == UpdateHosts.DOWNLOAD_LOG_PATH -> UPDATE_DOWNLOAD
            event.path == ModelDownloadTag.LOG_PATH -> SPEECH_MODELS
            event.web -> if (event.method == "GET") PAGE else SEARCH
            event.outcome == NetworkOutcome.BLOCKED -> NOT_ALLOWED
            event.method == "GET" && event.path.endsWith("/models") -> MODELS
            else -> PROVIDER
        }
    }
}

/** The bytes that several requests sent and received, as far as they were measured. */
internal data class Traffic(val sent: Long, val received: Long) {
    companion object {
        /** Null when none of [events] was measured; a blocked one never reached the network. */
        fun of(events: List<NetworkEvent>): Traffic? = events.filter { it.outcome != NetworkOutcome.BLOCKED && it.requestBytes != null }.ifEmpty { null }
            ?.let { measured -> Traffic(measured.sumOf { it.requestBytes ?: 0 }, measured.sumOf { it.responseBytes ?: 0 }) }
    }
}

/** The [requests] of one [purpose], oldest first. */
internal data class NetworkContact(val purpose: ContactPurpose, val requests: List<LogEntry<NetworkEvent>>) {
    val key: Long get() = requests.first().id
    val events: List<NetworkEvent> get() = requests.map { it.event }

    override fun toString(): String = "NetworkContact(purpose=$purpose, requests=${requests.size})"
}

/** What the network log's page lists: whom Kestrel contacted for one task, or, with no [task], for itself. */
internal data class NetworkPart(val atMillis: Long, val task: String?, val contacts: List<NetworkContact>) {
    val events: List<NetworkEvent> get() = contacts.flatMap { it.events }

    override fun toString(): String = "NetworkPart(contacts=$contacts)"
}

/** The network log by task and by whom Kestrel contacted (spec 13.5). */
internal object NetworkStory {
    /** The parts of [entries], which the log gives newest first, in the order in which they began. */
    fun of(entries: List<LogEntry<NetworkEvent>>): List<NetworkPart> {
        val groups = mutableListOf<MutableList<LogEntry<NetworkEvent>>>()
        val tasks = mutableMapOf<String, MutableList<LogEntry<NetworkEvent>>>()
        for (entry in entries.asReversed()) {
            val task = entry.event.taskId
            val known = if (task != null) tasks[task] else groups.lastOrNull()?.takeIf { joins(it.last().event, entry.event) }
            val group = known ?: mutableListOf<LogEntry<NetworkEvent>>().also { new ->
                groups += new
                task?.let { tasks[it] = new }
            }
            group += entry
        }
        return groups.map(::part)
    }

    /**
     * [parts] with those that follow each other for the same words of the owner as one, by each task's request in [requests]: a
     * task that was paused and went on has an ID for each round, and the activity log's page shows it as one task too.
     */
    fun joined(parts: List<NetworkPart>, requests: Map<String, String>): List<NetworkPart> = parts.fold(mutableListOf()) { joined, part ->
        val before = joined.lastOrNull()
        val words = part.task?.let(requests::get)
        if (before != null && words != null && before.task?.let(requests::get) == words) {
            joined[joined.lastIndex] = part((before.contacts + part.contacts).flatMap { it.requests }.sortedBy { it.id })
        } else {
            joined += part
        }
        joined
    }

    private fun part(entries: List<LogEntry<NetworkEvent>>): NetworkPart {
        val contacts = entries.groupBy { ContactPurpose.of(it.event) }.map { (purpose, requests) -> NetworkContact(purpose, requests) }
        return NetworkPart(entries.first().timestampMillis, entries.first().event.taskId, contacts)
    }

    // Kestrel's own requests of one purpose are one part while nothing else comes between them.
    private fun joins(before: NetworkEvent, event: NetworkEvent): Boolean = before.taskId == null && ContactPurpose.of(before) == ContactPurpose.of(event)
}

/** The words of the network log's page that its events decide. */
internal object NetworkWords {
    fun requests(count: Int): String = if (count == 1) "1 request" else "$count requests"

    /** Whether [event] got no useful answer: an answer that is itself an error counts too. */
    fun failed(event: NetworkEvent): Boolean = event.outcome == NetworkOutcome.FAILED || refused(event)

    /** Whether the server answered [event] with an error. */
    fun refused(event: NetworkEvent): Boolean = event.outcome == NetworkOutcome.COMPLETED && (event.status ?: 0) >= FIRST_ERROR

    /** What did not go as usual in [events]: "1 didn't work · 2 blocked by Kestrel"; null when all did. */
    fun problems(events: List<NetworkEvent>): String? = listOfNotNull(
        counted(events.count(::failed), "didn't work"),
        counted(events.count { it.outcome == NetworkOutcome.BLOCKED }, "blocked by Kestrel, nothing sent"),
        counted(events.count { it.outcome == NetworkOutcome.UNFINISHED }, "cut off when Kestrel was closed"),
    ).joinToString(" · ").ifEmpty { null }

    /** Why [event] got no useful answer, in plain words beside the log's own; null when it got one or still runs. */
    fun reason(event: NetworkEvent): String? = when (event.outcome) {
        NetworkOutcome.RUNNING -> null
        NetworkOutcome.BLOCKED -> "Kestrel doesn't allow this address, so it sent nothing."
        NetworkOutcome.UNFINISHED -> "Kestrel was closed during the request."
        NetworkOutcome.FAILED -> when (event.detail) {
            "SocketTimeoutException", "InterruptedIOException" -> "The server didn't answer in time."
            "UnknownHostException" -> "The server wasn't found. The phone may have been offline."
            "ConnectException", "NoRouteToHostException" -> "The server couldn't be reached."
            else -> "The connection broke off."
        }
        NetworkOutcome.COMPLETED -> when (event.status ?: 0) {
            in 0 until FIRST_ERROR -> null
            401, 403 -> "The server refused the request."
            404, 410 -> "The server doesn't have what Kestrel asked for."
            429 -> "The server was busy, or a limit was reached."
            in 500..599 -> "The server had a problem."
            else -> "The server couldn't use the request."
        }
    }

    /** The hosts of [events] in brief: the first [SHOWN], and how many more. */
    fun hosts(events: List<NetworkEvent>): String = events.map { it.host }.distinct()
        .let { hosts -> hosts.take(SHOWN).joinToString(", ") + if (hosts.size > SHOWN) " and ${hosts.size - SHOWN} more" else "" }

    private fun counted(count: Int, words: String): String? = if (count == 0) null else "$count $words"

    private const val SHOWN = 3
    private const val FIRST_ERROR = 400
}

/**
 * Finds the request of [task] in the activity log, read back from one of the task's own network requests: a run writes the
 * request before it contacts anyone, so another task's request on the way means that this one has none.
 */
internal class RequestFinder(private val task: String) {
    var request: String? = null
        private set

    /** Takes [entry], an older one each time, and says whether to go on. */
    fun visit(entry: LogEntry<ActivityEvent>): Boolean {
        val said = entry.event.takeIf { it.kind == ActivityKind.NOTE }?.let { TaskLogLines.note(it.text) } as? TaskLogLine.Request ?: return true
        if (entry.event.taskId == task) request = said.text
        return false
    }
}
