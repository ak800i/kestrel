package dev.kestrel.agent

import dev.kestrel.agent.observe.Quoting
import dev.kestrel.safety.AgentFreeApps
import dev.kestrel.safety.EmergencyGuard
import dev.kestrel.safety.EmergencyNumbers
import dev.kestrel.safety.SafetyEnvironment
import dev.kestrel.safety.SafetySettings

/**
 * The settings that `:app` reads from `SettingsStore` when a task starts (design D1, D13, D16 and D18): the safety
 * settings (mode, test mode and the owner's names), the agent-free apps, Android's emergency-number check, the phone
 * packages with the default phone app, the debug-only [selfChatAliases], which only the hook `agent-settings` fills and
 * which are empty by default (review B M8), and [datamarking], the switch "Mark untrusted text" (design D13 of
 * sub-project 6), which has no default here: its one default is :app's `AdvancedSettings.DATAMARKING_DEFAULT`, so every
 * caller names the state that its rounds use, and [dataTools], the switch "Use data tools" (plan 9B, decision 20), on by
 * default, off when Kestrel works only through the screen (`Capabilities`), and [network], the choice of the page "Network access"
 * (D55), restricted by default, and [webSearch], whether the round's profile can search the web, and
 * [allFiles], whether Android gives Kestrel All-files access when the round starts (D56). toString prints no name and no address (D25).
 */
data class AgentSettings(
    val safety: SafetySettings = SafetySettings(),
    val agentFree: AgentFreeApps = AgentFreeApps(),
    val emergency: EmergencyNumbers = EmergencyNumbers.UNKNOWN,
    val phonePackages: Set<String> = EmergencyGuard.PHONE_PACKAGES,
    val selfChatAliases: Map<String, String> = emptyMap(),
    val datamarking: Boolean,
    val dataTools: Boolean = true,
    val network: NetworkAccess = NetworkAccess.RESTRICTED,
    val webSearch: Boolean = false,
    val allFiles: Boolean = false,
) {
    /** How a run with these settings quotes untrusted text, and a round its records block (design D13 of sub-project 6). */
    val quoting: Quoting get() = Quoting(datamarking)

    /** What `SafetyCheck` needs besides the settings. */
    val environment: SafetyEnvironment
        get() = SafetyEnvironment(
            isAgentFree = agentFree::isAgentFree,
            emergency = emergency,
            phonePackages = phonePackages,
            selfChatAliases = selfChatAliases,
        )

    /** Where the agent never acts and no link may lead: Kestrel, the agent-free apps and Play services (D16, D32 item 12). */
    fun closed(packageName: String?): Boolean = agentFree.isAgentFree(packageName) || packageName == AgentFreeApps.PLAY_SERVICES

    override fun toString(): String =
        "AgentSettings(safety=$safety, agentFree=${agentFree.effective.size}, phonePackages=${phonePackages.size}, " +
            "selfChatAliases=${selfChatAliases.size}, datamarking=$datamarking, dataTools=$dataTools, network=$network, webSearch=$webSearch, allFiles=$allFiles)"
}
