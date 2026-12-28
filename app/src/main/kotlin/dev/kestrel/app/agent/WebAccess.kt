package dev.kestrel.app.agent

import dev.kestrel.agent.AgentSettings
import dev.kestrel.agent.port.ModelPort
import dev.kestrel.agent.port.ProviderSearch
import dev.kestrel.agent.tools.Capabilities
import dev.kestrel.datatools.web.WebTool
import dev.kestrel.privacy.web.Rendering
import dev.kestrel.privacy.web.WebAnswer

/**
 * What web research (D55) needs from Kestrel's parts: [openLease] opens the network gateway for the web, [fetch] requests
 * one page for a task, and [render] gives a page as its scripts write it.
 */
internal class WebAccess(
    private val openLease: () -> AutoCloseable,
    private val fetch: suspend (address: String, taskId: String) -> WebAnswer,
    private val render: suspend (page: WebAnswer.Page, taskId: String) -> Rendering,
) {
    /**
     * The web access of the round [taskId] with [search], its profile's search, or null when its [capabilities] have none.
     * It reaches nothing before [RoundWeb.open].
     */
    fun round(capabilities: Capabilities, taskId: String, search: ProviderSearch?): RoundWeb? {
        if (!capabilities.web) return null
        val tool = WebTool({ fetch(it, taskId) }, { render(it, taskId) }, search?.let { service -> { query -> service.search(query, taskId) } })
        return RoundWeb(tool, openLease)
    }

    companion object {
        /** The search of a round with [settings] and [model]; a round without web access does not ask for it. */
        suspend fun search(settings: AgentSettings, model: ModelPort): ProviderSearch? = if (Capabilities.of(settings).web) model.webSearch() else null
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
