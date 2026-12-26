package dev.kestrel.agent.loop

import dev.kestrel.agent.AgentSettings
import dev.kestrel.agent.prompt.SystemPrompt
import dev.kestrel.agent.tools.Capabilities
import dev.kestrel.agent.tools.Tools
import dev.kestrel.providers.chat.ToolSpec

/**
 * The fixed part of every step request of a run (design D3; plan 9B, R2-7): the system prompt and the tools that its
 * effective settings give. A run's conversation and a replay of one of its requests both take it from [of], so that a
 * replay sends what this build would send.
 */
class StepFrame private constructor(val system: String, val tools: List<ToolSpec>) {
    override fun toString(): String = "StepFrame(systemLength=${system.length}, tools=${tools.size})"

    companion object {
        /** The fixed part of a run with [settings], its effective settings. */
        fun of(settings: AgentSettings): StepFrame {
            val capabilities = Capabilities.of(settings)
            return StepFrame(SystemPrompt.of(capabilities, settings.quoting.marked), Tools.offered(capabilities))
        }
    }
}
