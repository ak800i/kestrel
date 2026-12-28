package dev.kestrel.app.agent

import dev.kestrel.agent.tools.Capabilities
import dev.kestrel.datatools.web.WebSearch
import dev.kestrel.datatools.web.WebTool
import dev.kestrel.privacy.web.WebAnswer

/**
 * What web research (D55) needs from Kestrel's parts: [openLease] opens the network gateway for the web, [fetch] requests
 * one page for a task, and [search] is the search service, which Kestrel does not have yet.
 */
internal class WebAccess(
    private val openLease: () -> AutoCloseable,
    private val fetch: suspend (address: String, taskId: String) -> WebAnswer,
    private val search: WebSearch? = null,
) {
    val hasSearch: Boolean get() = search != null

    /** The web access of the round [taskId], or null when its [capabilities] have none. It reaches nothing before [RoundWeb.open]. */
    fun round(capabilities: Capabilities, taskId: String): RoundWeb? {
        if (!capabilities.web) return null
        return RoundWeb(WebTool({ address -> fetch(address, taskId) }, search), openLease)
    }
}

/** A round's web tools, with the lease that lets them through the gateway from [open] until [close]. */
internal class RoundWeb(val tool: WebTool, private val openLease: () -> AutoCloseable) : AutoCloseable {
    private var lease: AutoCloseable? = null

    fun open() {
        lease = openLease()
    }

    override fun close() {
        lease?.close()
        lease = null
    }
}

/** Ends what a round started, each part also when an earlier one throws: its [web] access, the touch watcher and its data. */
internal suspend fun releaseRound(web: RoundWeb?, stopWatcher: suspend () -> Unit, forgetTask: () -> Unit) {
    try {
        web?.close()
    } finally {
        try {
            stopWatcher()
        } finally {
            forgetTask()
        }
    }
}
