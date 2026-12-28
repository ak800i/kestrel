package dev.kestrel.agent.tools

import dev.kestrel.agent.AgentSettings
import dev.kestrel.agent.NetworkAccess

/**
 * What a round may use besides the screen (plan 9B, decision 20 and R2-7), from its effective settings: the one input of
 * the tools that the round offers ([Tools.offered]) and of every sentence of the system prompt and of the tools'
 * descriptions that depends on them (`SystemPrompt.of`). [dataTools] is the owner's "Use data tools" on the Advanced
 * page, or an evaluation session's override of it: off, Kestrel works only through the screen, and the data tools and the
 * intent tools are neither described nor accepted. [web] is web access (D55): the tools that search the web and read its
 * pages without the screen, which are data tools too, so a round without those has no web access either.
 */
data class Capabilities(val dataTools: Boolean, val web: Boolean = false) {
    init {
        require(dataTools || !web) { "Web access needs the data tools" }
    }

    companion object {
        /** Every tool, as "Use data tools" on and full network access give it. */
        val ALL = Capabilities(dataTools = true, web = true)

        /** Every value that a round's capabilities can have. */
        internal val POSSIBLE = listOf(Capabilities(dataTools = false), Capabilities(dataTools = true), ALL)

        /** The capabilities of a round with [settings], its effective settings. */
        fun of(settings: AgentSettings): Capabilities = of(settings.dataTools, settings.network)

        /** The capabilities that the owner's switch "Use data tools" and his choice of network access give together. */
        fun of(dataTools: Boolean, network: NetworkAccess): Capabilities =
            Capabilities(dataTools, web = dataTools && network == NetworkAccess.FULL)
    }
}
