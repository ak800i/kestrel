package dev.kestrel.agent.tools

import dev.kestrel.agent.AgentSettings

/**
 * What a round may use besides the screen (plan 9B, decision 20 and R2-7), from its effective settings: the one input of
 * the tools that the round offers ([Tools.offered]) and of every sentence of the system prompt and of the tools'
 * descriptions that depends on them (`SystemPrompt.of`). [dataTools] is the owner's "Use data tools" on the Advanced
 * page, or an evaluation session's override of it: off, Kestrel works only through the screen, and the data tools and the
 * intent tools are neither described nor accepted.
 */
data class Capabilities(val dataTools: Boolean) {
    companion object {
        /** Every tool, as "Use data tools" on gives it. */
        val ALL = Capabilities(dataTools = true)

        /** The capabilities of a round with [settings], its effective settings. */
        fun of(settings: AgentSettings): Capabilities = Capabilities(dataTools = settings.dataTools)
    }
}
