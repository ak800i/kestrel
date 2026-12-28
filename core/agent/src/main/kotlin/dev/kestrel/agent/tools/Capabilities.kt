package dev.kestrel.agent.tools

import dev.kestrel.agent.AgentSettings
import dev.kestrel.agent.NetworkAccess

/**
 * What a round may use besides the screen (plan 9B, decision 20 and R2-7), from its effective settings: the one input of
 * the tools that the round offers ([Tools.offered]) and of every sentence of the system prompt and of the tools'
 * descriptions that depends on them (`SystemPrompt.of`). [dataTools] is the owner's "Use data tools" on the Advanced
 * page, or an evaluation session's override of it: off, Kestrel works only through the screen, and the data tools and the
 * intent tools are neither described nor accepted. [web] is web access (D55): reading web pages without the
 * screen, by a data tool too, so a round without those has no web access either. [webSearch] says whether a search service
 * is available besides, without which the model opens a search on the screen. [files] is Android's All-files access (D56),
 * which the file tools need.
 */
data class Capabilities(val dataTools: Boolean, val web: Boolean = false, val webSearch: Boolean = false, val files: Boolean = false) {
    init {
        require(dataTools || !web) { "Web access needs the data tools" }
        require(web || !webSearch) { "A web search needs web access" }
        require(dataTools || !files) { "The file tools are data tools" }
    }

    companion object {
        /** Every tool, as "Use data tools" on, full network access, a search service and All-files access give it. */
        val ALL = Capabilities(dataTools = true, web = true, webSearch = true, files = true)

        /** Every value that a round's capabilities can have. */
        internal val POSSIBLE = listOf(Capabilities(dataTools = false)) + listOf(false, true).flatMap { files ->
            listOf(false to false, true to false, true to true).map { (web, search) -> Capabilities(dataTools = true, web, search, files) }
        }

        /** The capabilities of a round with [settings], its effective settings. */
        fun of(settings: AgentSettings): Capabilities = of(settings.dataTools, settings.network, settings.webSearch, settings.allFiles)

        /** The capabilities that the owner's switch "Use data tools", his choice of network access, a search service and Android's All-files access give together. */
        fun of(dataTools: Boolean, network: NetworkAccess, webSearch: Boolean = false, allFiles: Boolean = false): Capabilities {
            val web = dataTools && network == NetworkAccess.FULL
            return Capabilities(dataTools, web, webSearch = web && webSearch, files = dataTools && allFiles)
        }
    }
}
